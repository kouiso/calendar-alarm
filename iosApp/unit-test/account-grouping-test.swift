import XCTest
@testable import iosApp

/// 設定のカレンダーの欄を、アカウントごとに分ける規則 (#205)
final class AccountGroupingTests: XCTestCase {
    private func calendar(_ id: String, account: String = "work@example.com", accountId: String = "src-work", isPrimary: Bool = false) -> CalendarSource {
        CalendarSource(id: id, name: id, accountName: account, color: 0, isPrimary: isPrimary, accountId: accountId)
    }

    func testSameNameDifferentSourceStaySeparate() {
        let groups = AccountGrouping.groups([calendar("a", accountId: "src-2"), calendar("b", accountId: "src-1")])
        XCTAssertEqual(groups.map(\.key), ["src-1", "src-2"])
        XCTAssertEqual(groups.map { $0.calendars.map(\.id) }, [["b"], ["a"]])
    }

    func testAccountsAreInNameOrderWithPrimaryCalendarFirst() {
        let groups = AccountGrouping.groups([
            calendar("端末", account: "", accountId: "src-0"), calendar("a"), calendar("z", isPrimary: true),
            calendar("家", account: "Me@example.com", accountId: "src-z"),
        ])
        XCTAssertEqual(groups.map(\.key), ["src-z", "src-work", "src-0"])
        XCTAssertEqual(groups[1].calendars.map(\.id), ["z", "a"])
    }

    func testRingCountCountsEnabledOnly() {
        let count = AccountGrouping.ringCount([calendar("a"), calendar("b"), calendar("c")]) { $0 != "b" }
        XCTAssertEqual(count.total, 3)
        XCTAssertEqual(count.ringing, 2)
    }

    func testToggleCollapsedRoundTrip() {
        let first = AccountGrouping.toggled("", account: "b")
        XCTAssertEqual(AccountGrouping.collapsed(first), ["b"])
        let second = AccountGrouping.toggled(first, account: "a")
        XCTAssertEqual(second, "a\nb\n")
        XCTAssertEqual(AccountGrouping.collapsed(second), ["a", "b"])
        let third = AccountGrouping.toggled(second, account: "b")
        XCTAssertEqual(AccountGrouping.collapsed(third), ["a"])
        XCTAssertEqual(AccountGrouping.toggled(third, account: "a"), "")
        XCTAssertEqual(AccountGrouping.collapsed(""), [])
    }

    func testToggleCollapsedWithEmptyKey() {
        let folded = AccountGrouping.toggled("", account: "")
        XCTAssertEqual(AccountGrouping.collapsed(folded), [""])
        let both = AccountGrouping.toggled(folded, account: "a")
        XCTAssertEqual(AccountGrouping.collapsed(both), ["", "a"])
        XCTAssertEqual(AccountGrouping.toggled(folded, account: ""), "")
    }
}
