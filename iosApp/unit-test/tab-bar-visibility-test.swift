import XCTest
import SwiftUI
@testable import iosApp

/// 下タブを隠す画面が出ている間だけ、帯が消える (#409)
@MainActor
final class TabBarVisibilityTests: XCTestCase {
    func testHiddenUntilEveryScreenIsGone() {
        let tabBar = TabBarVisibility()
        let (a, b) = (UUID(), UUID())
        XCTAssertFalse(tabBar.isHidden)
        tabBar.hide(a)
        tabBar.hide(b)
        XCTAssertTrue(tabBar.isHidden)
        tabBar.show(a)
        XCTAssertTrue(tabBar.isHidden)
        tabBar.show(b)
        XCTAssertFalse(tabBar.isHidden)
    }

    @Observable final class Route { var path: [Int] = [] }

    private struct Stack: View {
        @Bindable var route: Route
        var body: some View {
            NavigationStack(path: $route.path) {
                Text(verbatim: "root").navigationDestination(for: Int.self) { _ in
                    Text(verbatim: "pushed").hidesNightTabBar()
                }
            }
        }
    }

    func testPushHidesAndPopShows() async throws {
        let (tabBar, route) = (TabBarVisibility(), Route())
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: Stack(route: route).environment(tabBar))
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        func settles(hidden: Bool) async throws -> Bool {
            for _ in 0..<50 where tabBar.isHidden != hidden { try await Task.sleep(nanoseconds: 100_000_000) }
            return tabBar.isHidden == hidden
        }
        try await Task.sleep(nanoseconds: 500_000_000)
        XCTAssertFalse(tabBar.isHidden)
        route.path = [1]
        let hidden = try await settles(hidden: true)
        XCTAssertTrue(hidden)
        route.path = []
        let shown = try await settles(hidden: false)
        XCTAssertTrue(shown)
    }

    /// 帯は画面の下に付き、ホームの線の後ろまで同じ色で続く (#353)
    func testBarIsAttachedToTheBottom() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        let frame = NightTabFrame(tab: .constant(1), accent: AppPalette.amber.accent, toast: ToastCenter()) {
            Color.red.ignoresSafeArea()
        }
        window.overrideUserInterfaceStyle = .light
        window.rootViewController = UIHostingController(rootView: frame)
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        try await Task.sleep(nanoseconds: 1_000_000_000)

        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(bounds: window.bounds, format: format).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let height = Int(window.bounds.height), width = Int(window.bounds.width)
        var pixels = [UInt8](repeating: 0, count: width * height * 4)
        let context = try XCTUnwrap(CGContext(data: &pixels, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                                              space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        context.draw(try XCTUnwrap(image.cgImage), in: CGRect(x: 0, y: 0, width: width, height: height))
        for x in [1, width - 2] {
            let bar = (0..<height).reversed().prefix { y in pixels[(y * width + x) * 4 + 1] > 200 }.count
            XCTAssertEqual(Double(bar), Double(window.safeAreaInsets.bottom + NightTabBarMetrics.height), accuracy: 2, "x=\(x)")
        }
    }
}
