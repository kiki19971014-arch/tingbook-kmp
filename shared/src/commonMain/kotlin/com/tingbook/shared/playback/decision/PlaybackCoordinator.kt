package com.tingbook.shared.playback.decision

import com.tingbook.shared.model.SourceType
import com.tingbook.shared.remote.ResolveResult
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 事件泵 + 命令执行 + 异步代次守卫。
 * 宿主须在主线程泵入事件；内部以 synchronized 保护状态，异步换链在 scope 中挂起，
 * 结果经 [onEvent] 回灌（宿主 scope 的 dispatcher 应切回主线程）。
 */
class PlaybackCoordinator(
    private val sink: EngineSink,
    private val services: PlaybackServices,
    private val scope: CoroutineScope
) {
    val engine: PlaybackDecisionEngine = PlaybackDecisionEngine()
    val state: PlaybackState get() = engine.state
    private val lock = SynchronizedObject()

    fun onEvent(event: PlaybackEvent): List<PlaybackCommand> {
        val commands = synchronized(lock) {
            val extra = when (event) {
                is PlaybackEvent.PlayBook -> syncConfig(event.tracks.firstOrNull()?.bookId.orEmpty())
                is PlaybackEvent.RestartBook -> syncConfig(event.tracks.firstOrNull()?.bookId.orEmpty())
                is PlaybackEvent.UpdateGlobalSkip -> {
                    services.persistGlobalSkip(event.settings)
                    emptyList()
                }
                is PlaybackEvent.UpdateBookSkipOverride -> {
                    val bookId = state.currentBookId
                    if (bookId.isNotBlank()) services.persistBookSkipOverride(bookId, event.settings)
                    emptyList()
                }
                is PlaybackEvent.ClearBookProgress -> {
                    services.clearBookProgress(event.bookId, event.trackIds)
                    emptyList()
                }
                else -> emptyList()
            }
            extra + engine.submit(event)
        }
        commands.forEach(::execute)
        return commands
    }

    /** 切书时从 P3 存储同步 skip / 倍速配置到纯状态机 */
    private fun syncConfig(bookId: String): List<PlaybackCommand> {
        val cmds = mutableListOf<PlaybackCommand>()
        cmds += engine.submit(PlaybackEvent.UpdateGlobalSkip(services.globalSkip()))
        cmds += engine.submit(
            PlaybackEvent.UpdateBookSkipOverride(bookId.takeIf { it.isNotBlank() }?.let { services.bookSkip(it) })
        )
        cmds += engine.submit(PlaybackEvent.SetSpeed(services.speedFor(bookId)))
        return cmds
    }

    private fun execute(command: PlaybackCommand) {
        when (command) {
            is PlaybackCommand.LoadPlaylist -> {
                sink.loadPlaylist(command)
                sink.setSpeed(services.speedFor(command.tracks.getOrNull(command.startIndex)?.bookId.orEmpty()))
            }
            is PlaybackCommand.SeekTo -> sink.seekTo(command)
            is PlaybackCommand.ReplaceItems -> sink.replaceItems(command)
            is PlaybackCommand.Pause -> sink.pause(command.reason)
            PlaybackCommand.Play -> sink.play()
            is PlaybackCommand.SetSpeed -> {
                sink.setSpeed(command.speed)
                val bookId = synchronized(lock) { state.currentBookId }
                if (bookId.isNotBlank()) services.persistBookSpeed(bookId, command.speed)
                else services.persistGlobalSpeed(command.speed)
            }
            is PlaybackCommand.SetAudioFocus -> {
                sink.setAudioFocus(command.enabled)
                services.persistAudioFocus(command.enabled)
            }
            is PlaybackCommand.EmitError -> sink.onError(command.message)
            PlaybackCommand.ClearError -> sink.clearError()
            is PlaybackCommand.PersistTrackPosition ->
                services.persistTrackPosition(command.trackId, command.positionMs)
            is PlaybackCommand.PersistBookProgress -> services.persistBookProgress(command.progress)
            is PlaybackCommand.MarkCompleted -> services.markCompleted(command.trackId)
            is PlaybackCommand.ClearCompleted -> services.clearCompleted(command.trackIds)
            is PlaybackCommand.ClearLinkCache -> services.clearLinkCache(command.keys)
            PlaybackCommand.TrimCacheOnEpisodeCompleted -> services.trimCacheOnEpisodeCompleted()
            is PlaybackCommand.LogDiagnostics -> services.logDiagnostics(command.tag, command.message)

            is PlaybackCommand.RequestResolveWindow -> resolveWindow(command)
            is PlaybackCommand.RequestResolveAndJump -> resolveAndJump(command)
        }
    }

    private fun generationMatches(
        playGen: Int,
        trackGen: Int,
        snapshot: List<com.tingbook.shared.model.Track>
    ): Boolean = synchronized(lock) {
        state.playGeneration == playGen &&
            state.trackGeneration == trackGen &&
            state.playlist.map { it.id } == snapshot.map { it.id }
    }

    private fun samePlayGeneration(playGen: Int): Boolean = synchronized(lock) {
        state.playGeneration == playGen
    }

    private fun resolveWindow(command: PlaybackCommand.RequestResolveWindow) {
        onEvent(PlaybackEvent.ResolveWindowStarted(command.center, command.playGeneration, command.trackGeneration))
        val snapshot = synchronized(lock) {
            if (state.playGeneration != command.playGeneration ||
                state.trackGeneration != command.trackGeneration
            ) null else state.playlist.toList()
        } ?: return
        val source = snapshot.firstOrNull()?.source
        val from = PlaybackRules.windowRange(command.center, snapshot.lastIndex)
        val targets = from.filter { i ->
            val t = snapshot.getOrNull(i) ?: return@filter false
            PlaybackRules.isRemoteNetDisk(t.source) &&
                (command.initial || PlaybackRules.isPlaceholder(t))
        }
        val cookie = services.cookieFor(source)
        if (!PlaybackRules.isRemoteNetDisk(source) || targets.isEmpty() || cookie.isBlank()) {
            if (cookie.isBlank() && PlaybackRules.isRemoteNetDisk(source)) {
                onEvent(
                    PlaybackEvent.ResolveWindowFailed(
                        command.playGeneration, command.trackGeneration, "登录状态为空", emptySet()
                    )
                )
            }
            onEvent(PlaybackEvent.ResolveFinished(command.playGeneration, command.trackGeneration))
            return
        }
        val paths = targets.mapNotNull { snapshot.getOrNull(it)?.let { t -> PlaybackRules.stripPlaceholder(t.path) } }
        val gen = command.playGeneration
        val tgen = command.trackGeneration
        scope.launch {
            try {
                if (!generationMatches(gen, tgen, snapshot)) return@launch
                val result = services.resolve(paths, source ?: SourceType.QUARK, cookie)
                if (!generationMatches(gen, tgen, snapshot)) return@launch
                val resolved = result.getOrDefault(ResolveResult(reason = "网络请求失败"))
                if (resolved.urls.isEmpty()) {
                    onEvent(PlaybackEvent.ResolveWindowFailed(gen, tgen, resolved.reason, resolved.limitedFids))
                    return@launch
                }
                val updated = snapshot.toMutableList()
                val resolvedIndices = mutableListOf<Int>()
                targets.forEachIndexed { k, i ->
                    val path = paths.getOrNull(k) ?: return@forEachIndexed
                    val old = updated.getOrNull(i) ?: return@forEachIndexed
                    val url = resolved.urls[path]?.takeIf { it.isNotBlank() }
                    if (url == null) {
                        // 首轮解析未拿到直链的窗口项转为占位地址，绝不提交引擎
                        if (command.initial) updated[i] = old.copy(path = PlaybackRules.placeholderFor(path))
                        return@forEachIndexed
                    }
                    updated[i] = old.copy(
                        path = url,
                        playUa = resolved.uaByFid[path].orEmpty(),
                        playCookie = resolved.cookieByFid[path].orEmpty()
                    )
                    resolvedIndices.add(i)
                }
                if (resolvedIndices.isNotEmpty() || command.initial) {
                    onEvent(PlaybackEvent.ResolveWindowSucceeded(gen, tgen, updated, resolvedIndices))
                } else {
                    onEvent(PlaybackEvent.ResolveWindowFailed(gen, tgen, resolved.reason, resolved.limitedFids))
                }
            } finally {
                if (samePlayGeneration(gen)) onEvent(PlaybackEvent.ResolveFinished(gen, tgen))
            }
        }
    }

    private fun resolveAndJump(command: PlaybackCommand.RequestResolveAndJump) {
        onEvent(PlaybackEvent.ResolveWindowStarted(command.index, command.playGeneration, command.trackGeneration))
        val snapshot = synchronized(lock) {
            if (state.playGeneration != command.playGeneration ||
                state.trackGeneration != command.trackGeneration
            ) null else state.playlist.toList()
        } ?: return
        val index = command.index
        val target = snapshot.getOrNull(index)
        val source = target?.source ?: snapshot.firstOrNull()?.source
        val cookie = services.cookieFor(source)
        if (target == null || !PlaybackRules.isRemoteNetDisk(source) || cookie.isBlank()) {
            onEvent(
                PlaybackEvent.ResolveJumpFailed(
                    command.playGeneration, command.trackGeneration, "登录状态为空", emptySet()
                )
            )
            onEvent(PlaybackEvent.ResolveFinished(command.playGeneration, command.trackGeneration))
            return
        }
        val from = PlaybackRules.windowRange(index, snapshot.lastIndex)
        val targets = from.filter { i -> PlaybackRules.isPlaceholder(snapshot.getOrNull(i)) }
        val paths = targets.mapNotNull { snapshot.getOrNull(it)?.let { t -> PlaybackRules.stripPlaceholder(t.path) } }
        val gen = command.playGeneration
        val tgen = command.trackGeneration
        scope.launch {
            try {
                if (!generationMatches(gen, tgen, snapshot) || index !in snapshot.indices) return@launch
                val result = services.resolve(paths, source ?: SourceType.QUARK, cookie)
                if (!generationMatches(gen, tgen, snapshot)) return@launch
                val resolved = result.getOrDefault(ResolveResult(reason = "网络请求失败"))
                val updated = snapshot.toMutableList()
                val resolvedIndices = mutableListOf<Int>()
                targets.forEachIndexed { k, i ->
                    val path = paths.getOrNull(k) ?: return@forEachIndexed
                    val url = resolved.urls[path]?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
                    val old = updated.getOrNull(i) ?: return@forEachIndexed
                    if (!PlaybackRules.isPlaceholder(old)) return@forEachIndexed
                    updated[i] = old.copy(
                        path = url,
                        playUa = resolved.uaByFid[path].orEmpty(),
                        playCookie = resolved.cookieByFid[path].orEmpty()
                    )
                    resolvedIndices.add(i)
                }
                val targetNow = updated.getOrNull(index)
                if (targetNow == null || PlaybackRules.isPlaceholder(targetNow)) {
                    onEvent(PlaybackEvent.ResolveJumpFailed(gen, tgen, resolved.reason, resolved.limitedFids))
                } else {
                    onEvent(
                        PlaybackEvent.ResolveJumpSucceeded(
                            gen, tgen, index, updated, resolvedIndices, resolved
                        )
                    )
                }
            } finally {
                if (samePlayGeneration(gen)) onEvent(PlaybackEvent.ResolveFinished(gen, tgen))
            }
        }
    }
}
