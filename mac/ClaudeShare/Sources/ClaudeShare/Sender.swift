import AppKit
import ApplicationServices

enum SharePayload {
    case text(String)
    case image(NSImage)
}

enum Sender {
    /// Puts the payload on the clipboard, opens the chosen chat, then pastes.
    /// Auto-paste needs Accessibility permission; without it the content stays
    /// on the clipboard so you can press Cmd+V yourself.
    static func send(_ payload: SharePayload, chatID: String?) {
        let pb = NSPasteboard.general
        pb.clearContents()
        switch payload {
        case .text(let s): pb.setString(s, forType: .string)
        case .image(let i): pb.writeObjects([i])
        }
        let url = chatID.map { URL(string: "https://claude.ai/chat/\($0)")! }
            ?? URL(string: "https://claude.ai/new")!
        NSWorkspace.shared.open(url)
        guard AXIsProcessTrusted() else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.0) { pressCommandV() }
    }

    static func pressCommandV() { press(key: 9) }      // V
    static func pressCommandC() { press(key: 8) }      // C

    private static func press(key: CGKeyCode) {
        let src = CGEventSource(stateID: .hidSystemState)
        for down in [true, false] {
            let e = CGEvent(keyboardEventSource: src, virtualKey: key, keyDown: down)
            e?.flags = .maskCommand
            e?.post(tap: .cghidEventTap)
        }
    }
}
