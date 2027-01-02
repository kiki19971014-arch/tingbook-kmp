import SwiftUI
import UIKit
import TingBookShared

/// P6 T05 主题配色：逐字对齐 Android `Theme.kt` 的 13 套 PaletteDef + 深浅三选。
/// iOS 14 兼容：仅使用 SwiftUI/UIKit iOS 14 API，全局字重保持 Normal（FlatTypography 约定）。
final class ThemePalette: ObservableObject {
    @Published var mode: String = "system"
    @Published var paletteId: String = "classic"

    private struct PaletteSpec {
        let id: String
        let name: String
        let accent: UInt32
        let accentLight: UInt32
        let lightAccent: UInt32
        let lightAccentLight: UInt32
        let lightContainer: UInt32
        let lightBackground: UInt32
        let lightSurface: UInt32
        let lightOnSurface: UInt32
        let darkBackground: UInt32
        let darkSurface: UInt32
        let darkSurfaceVariant: UInt32
        let darkOnSurface: UInt32
    }

    /// 顺序即设置页 ActionSheet 展示顺序；数值逐字取自 Android Theme.kt Palettes。
    private static let specs: [PaletteSpec] = [
        PaletteSpec(id: "classic", name: "经典橙",
                    accent: 0xFF6600, accentLight: 0xFFA060,
                    lightAccent: 0xFF6600, lightAccentLight: 0xFFA060,
                    lightContainer: 0xFFE0CC, lightBackground: 0xF7F7F7,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x222222,
                    darkBackground: 0x1A1A1E, darkSurface: 0x232328,
                    darkSurfaceVariant: 0x2C2C32, darkOnSurface: 0xE8E8EA),
        PaletteSpec(id: "applemusic", name: "Apple Music",
                    accent: 0xFC3C44, accentLight: 0xFF6B7A,
                    lightAccent: 0xFC3C44, lightAccentLight: 0xFF6B7A,
                    lightContainer: 0xFFE0E3, lightBackground: 0xFAF8F8,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x222020,
                    darkBackground: 0x1A1819, darkSurface: 0x242022,
                    darkSurfaceVariant: 0x2E292B, darkOnSurface: 0xECE8E9),
        PaletteSpec(id: "ocean", name: "深海蓝",
                    accent: 0x2E7CF6, accentLight: 0x6FA8FF,
                    lightAccent: 0x2E7CF6, lightAccentLight: 0x6FA8FF,
                    lightContainer: 0xDCEAFF, lightBackground: 0xF5F8FC,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x1B2430,
                    darkBackground: 0x141A22, darkSurface: 0x1E2630,
                    darkSurfaceVariant: 0x28323E, darkOnSurface: 0xE6ECF3),
        PaletteSpec(id: "forest", name: "森林绿",
                    accent: 0x2E9E5B, accentLight: 0x6CC98D,
                    lightAccent: 0x2E9E5B, lightAccentLight: 0x6CC98D,
                    lightContainer: 0xD9F2E2, lightBackground: 0xF5F9F6,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x1B2620,
                    darkBackground: 0x151C18, darkSurface: 0x1F2823,
                    darkSurfaceVariant: 0x29332D, darkOnSurface: 0xE6EDE8),
        PaletteSpec(id: "violet", name: "葡萄紫",
                    accent: 0x8B5CF6, accentLight: 0xB79CFF,
                    lightAccent: 0x8B5CF6, lightAccentLight: 0xB79CFF,
                    lightContainer: 0xEDE5FD, lightBackground: 0xF8F6FD,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x1F1B2E,
                    darkBackground: 0x191625, darkSurface: 0x232033,
                    darkSurfaceVariant: 0x2C2740, darkOnSurface: 0xECE8F5),
        PaletteSpec(id: "pink", name: "樱花粉",
                    accent: 0xEC4899, accentLight: 0xF9A8D4,
                    lightAccent: 0xEC4899, lightAccentLight: 0xF9A8D4,
                    lightContainer: 0xFCE4F1, lightBackground: 0xFDF6FA,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x2A1B24,
                    darkBackground: 0x1E161C, darkSurface: 0x292026,
                    darkSurfaceVariant: 0x33232D, darkOnSurface: 0xF2E8EE),
        PaletteSpec(id: "teal", name: "青碧色",
                    accent: 0x14B8A6, accentLight: 0x5EEAD4,
                    lightAccent: 0x14B8A6, lightAccentLight: 0x5EEAD4,
                    lightContainer: 0xD5F3EE, lightBackground: 0xF3FAF8,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x152622,
                    darkBackground: 0x131D1B, darkSurface: 0x1D2825,
                    darkSurfaceVariant: 0x223530, darkOnSurface: 0xE1EFEB),
        PaletteSpec(id: "amber", name: "琥珀金",
                    accent: 0xF59E0B, accentLight: 0xFCD34D,
                    lightAccent: 0xF59E0B, lightAccentLight: 0xFCD34D,
                    lightContainer: 0xFCECC7, lightBackground: 0xFDFAF3,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x2A2118,
                    darkBackground: 0x1D1A14, darkSurface: 0x27241D,
                    darkSurfaceVariant: 0x332C1E, darkOnSurface: 0xF2EDE3),
        PaletteSpec(id: "indigo", name: "靛蓝",
                    accent: 0x6366F1, accentLight: 0xA5B4FC,
                    lightAccent: 0x6366F1, lightAccentLight: 0xA5B4FC,
                    lightContainer: 0xE0E2FE, lightBackground: 0xF6F6FE,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x1C1D33,
                    darkBackground: 0x171827, darkSurface: 0x222335,
                    darkSurfaceVariant: 0x282A40, darkOnSurface: 0xE8E9F5),
        PaletteSpec(id: "rose", name: "玫红",
                    accent: 0xE11D48, accentLight: 0xFB7185,
                    lightAccent: 0xE11D48, lightAccentLight: 0xFB7185,
                    lightContainer: 0xFCE0E7, lightBackground: 0xFDF5F7,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x2A1A20,
                    darkBackground: 0x1E1519, darkSurface: 0x292026,
                    darkSurfaceVariant: 0x34232A, darkOnSurface: 0xF2E7EA),
        PaletteSpec(id: "sky", name: "天青",
                    accent: 0x0EA5E9, accentLight: 0x7DD3FC,
                    lightAccent: 0x0EA5E9, lightAccentLight: 0x7DD3FC,
                    lightContainer: 0xD8ECFA, lightBackground: 0xF3F9FD,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x142430,
                    darkBackground: 0x131C23, darkSurface: 0x1D2730,
                    darkSurfaceVariant: 0x22333F, darkOnSurface: 0xE0ECF3),
        PaletteSpec(id: "lime", name: "青柠",
                    accent: 0x65A30D, accentLight: 0xBEF264,
                    lightAccent: 0x65A30D, lightAccentLight: 0xBEF264,
                    lightContainer: 0xE6F3CF, lightBackground: 0xF7FAF2,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x1E2615,
                    darkBackground: 0x171B12, darkSurface: 0x21261B,
                    darkSurfaceVariant: 0x28311F, darkOnSurface: 0xE8EEDF),
        PaletteSpec(id: "grayscale", name: "黑白灰",
                    accent: 0x8A8A8A, accentLight: 0xB8B8B8,
                    lightAccent: 0x5E5E5E, lightAccentLight: 0x9E9E9E,
                    lightContainer: 0xE6E6E6, lightBackground: 0xF4F4F4,
                    lightSurface: 0xFFFFFF, lightOnSurface: 0x1C1C1C,
                    darkBackground: 0x1A1A1A, darkSurface: 0x252525,
                    darkSurfaceVariant: 0x323232, darkOnSurface: 0xEDEDED)
    ]

    static let knownIds: Set<String> = Set(specs.map { $0.id })
    static let paletteNames: [(id: String, name: String)] = specs.map { ($0.id, $0.name) }

    private let cancelHandle: SharedCancelHandle?
    private let settingsCallback: SettingsSnapshotCallbackAdapter?

    init() {
        let reg = DarwinPlatformRegistration.shared
        let storedMode = reg.settingsString(key: "theme_mode", default: "system")
        mode = ThemePalette.normalizedMode(storedMode)
        let storedPalette = reg.settingsString(key: "color_palette", default: "classic")
        paletteId = ThemePalette.normalizedPalette(storedPalette)

        // 与 SettingsObserveBridge 同源订阅 SettingsStore Flow；
        // ThemePalette 为 class，闭包弱捕获 self 避免「self -> CancelHandle -> Flow job -> callback -> self」循环。
        let callback = SettingsSnapshotCallbackAdapter { [weak self] theme, palette, _, _, _, _, _, _ in
            DispatchQueue.main.async {
                self?.mode = ThemePalette.normalizedMode(theme)
                self?.paletteId = ThemePalette.normalizedPalette(palette)
            }
        }
        settingsCallback = callback
        cancelHandle = reg.observeSettingsFlows(callback: callback)
    }

    deinit {
        cancelHandle?.cancel()
    }

    /// system 返回 nil（交给系统 appearance），dark/light 显式返回对应 ColorScheme。
    var colorScheme: ColorScheme? {
        switch mode {
        case "dark": return .dark
        case "light": return .light
        default: return nil
        }
    }

    var isDark: Bool {
        switch mode {
        case "dark": return true
        case "light": return false
        default: return UITraitCollection.current.userInterfaceStyle == .dark
        }
    }

    private var spec: PaletteSpec {
        ThemePalette.specs.first { $0.id == paletteId } ?? ThemePalette.specs[0]
    }

    var accent: Color {
        ThemePalette.color(isDark ? spec.accent : spec.lightAccent)
    }

    var accentLight: Color {
        ThemePalette.color(isDark ? spec.accentLight : spec.lightAccentLight)
    }

    var background: Color {
        ThemePalette.color(isDark ? spec.darkBackground : spec.lightBackground)
    }

    var surface: Color {
        ThemePalette.color(isDark ? spec.darkSurface : spec.lightSurface)
    }

    var surfaceVariant: Color {
        ThemePalette.color(isDark ? spec.darkSurfaceVariant : spec.lightContainer)
    }

    var onSurface: Color {
        ThemePalette.color(isDark ? spec.darkOnSurface : spec.lightOnSurface)
    }

    func setMode(_ mode: String) {
        let normalized = ThemePalette.normalizedMode(mode)
        DarwinPlatformRegistration.shared.putSettingsString(
            key: "theme_mode", value: normalized, commit: true
        )
        self.mode = normalized
    }

    func setPalette(_ id: String) {
        let normalized = ThemePalette.normalizedPalette(id)
        DarwinPlatformRegistration.shared.putSettingsString(
            key: "color_palette", value: normalized, commit: true
        )
        self.paletteId = normalized
    }

    private static func normalizedMode(_ value: String) -> String {
        (value == "dark" || value == "light") ? value : "system"
    }

    private static func normalizedPalette(_ value: String) -> String {
        knownIds.contains(value) ? value : "classic"
    }

    private static func color(_ rgb: UInt32) -> Color {
        Color(
            red: CGFloat((rgb >> 16) & 0xFF) / 255.0,
            green: CGFloat((rgb >> 8) & 0xFF) / 255.0,
            blue: CGFloat(rgb & 0xFF) / 255.0
        )
    }
}
