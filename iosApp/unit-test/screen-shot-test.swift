import XCTest
import SwiftUI
@testable import iosApp

/// 画面を実物の View のまま窓に入れて描き、見た目の証跡の画像を書き出す。
/// 書き出し先は環境変数 IOS_SHOT_DIR。無い時は何もしない
@MainActor
final class ScreenShotTests: XCTestCase {
    private var engine: Engine!
    private var window: UIWindow?
    private var outDir = ""

    override func setUp() async throws {
        guard let dir = ProcessInfo.processInfo.environment["IOS_SHOT_DIR"] else {
            throw XCTSkip("IOS_SHOT_DIR が無いので画像を書き出さない")
        }
        outDir = dir
        try FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
        engine = Engine(
            scheduler: FakeScheduler(),
            store: Store(fileURL: FileManager.default.temporaryDirectory.appendingPathComponent("store-\(UUID().uuidString).json"))
        )
    }

    override func tearDown() async throws {
        window?.isHidden = true
        window = nil
    }

    private func shoot<V: View>(
        _ name: String, _ view: V, height: CGFloat = 852, style: UIUserInterfaceStyle = .light
    ) async throws {
        let root = view
            .environmentObject(engine)
            .environmentObject(engine.store)
            .environmentObject(PermissionCenter())
            .nightFont()
        // NOTE: 場面 (scene) に属さない窓は iOS 26 では何も描かれない
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let shown = UIWindow(windowScene: scene)
        shown.frame = CGRect(x: 0, y: 0, width: 393, height: height)
        shown.windowLevel = .alert + 1
        shown.overrideUserInterfaceStyle = style
        shown.rootViewController = UIHostingController(rootView: root)
        shown.makeKeyAndVisible()
        window?.isHidden = true
        window = shown
        try await Task.sleep(nanoseconds: 1_500_000_000)
        let image = UIGraphicsImageRenderer(bounds: shown.bounds).image { _ in
            XCTAssertTrue(shown.drawHierarchy(in: shown.bounds, afterScreenUpdates: true), name)
        }
        try XCTUnwrap(image.pngData()).write(to: URL(fileURLWithPath: "\(outDir)/\(name).png"))
    }

    func testSettingsThemeMark() async throws {
        for theme in ["default", "indigo"] {
            engine.store.setThemeId(theme)
            for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
                try await shoot("settings-theme-\(theme)-\(suffix)", SettingsView(), height: 2600, style: style)
            }
        }
    }

    func testDiagnosticsCapacityWait() async throws {
        try await shoot("diagnostics-no-wait", NavigationStack { DiagnosticsView() })
        let through = Int64(Date().addingTimeInterval(6 * 86_400).timeIntervalSince1970 * 1000)
        engine.store.setCapacityWait(CapacityWait(count: 3, reservedThroughMillis: through))
        try await shoot("diagnostics-wait-light", NavigationStack { DiagnosticsView() })
        try await shoot("diagnostics-wait-dark", NavigationStack { DiagnosticsView() }, style: .dark)
        engine.store.setCapacityWait(CapacityWait(count: 3, reservedThroughMillis: nil))
        try await shoot("diagnostics-wait-unknown", NavigationStack { DiagnosticsView() })
    }
}
