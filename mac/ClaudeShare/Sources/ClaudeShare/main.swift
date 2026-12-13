import AppKit
import Carbon.HIToolbox

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var statusItem: NSStatusItem!
    private var hotKeys: [HotKey] = []

    func applicationDidFinishLaunching(_ n: Notification) {
        NSApp.servicesProvider = self           // right-click > Services > Share with Claude
        NSUpdateDynamicServices()

        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        statusItem.button?.image = NSImage(systemSymbolName: "sparkle", accessibilityDescription: "Claude Share")
        let m = NSMenu()
        m.addItem(withTitle: "Capture screenshot (⌘⇧S)", action: #selector(capture), keyEquivalent: "")
        m.addItem(withTitle: "Share selected text (⌃⌥C)", action: #selector(shareSelection), keyEquivalent: "")
        m.addItem(.separator())
        m.addItem(withTitle: "Set claude.ai session key…", action: #selector(setKey), keyEquivalent: "")
        m.addItem(withTitle: "Allow auto-paste (Accessibility)…", action: #selector(askAccessibility), keyEquivalent: "")
        m.addItem(.separator())
        m.addItem(withTitle: "Quit", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        m.items.forEach { $0.target = $0.action == #selector(NSApplication.terminate(_:)) ? NSApp : self }
        statusItem.menu = m

        hotKeys.append(HotKey(keyCode: kVK_ANSI_S, modifiers: cmdKey | shiftKey) { ScreenshotController.shared.start() })
        hotKeys.append(HotKey(keyCode: kVK_ANSI_C, modifiers: controlKey | optionKey) { [weak self] in self?.shareSelection() })
    }

    @objc func capture() { ScreenshotController.shared.start() }

    /// Copies whatever is selected in the front app, then offers the chat list.
    @objc func shareSelection() {
        let before = NSPasteboard.general.changeCount
        Sender.pressCommandC()
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) {
            let pb = NSPasteboard.general
            if pb.changeCount != before, let s = pb.string(forType: .string), !s.isEmpty {
                ChatPicker.show(.text(s))
            } else if let s = pb.string(forType: .string), !s.isEmpty {
                ChatPicker.show(.text(s))   // nothing new selected: offer the clipboard
            } else if let i = NSImage(pasteboard: pb) {
                ChatPicker.show(.image(i))
            }
        }
    }

    /// Called by macOS when you pick right-click > Services > Share with Claude.
    @objc func shareWithClaude(_ pboard: NSPasteboard, userData: String,
                               error: AutoreleasingUnsafeMutablePointer<NSString>) {
        if let s = pboard.string(forType: .string), !s.isEmpty {
            DispatchQueue.main.async { ChatPicker.show(.text(s)) }
        } else if let i = NSImage(pasteboard: pboard) {
            DispatchQueue.main.async { ChatPicker.show(.image(i)) }
        } else {
            error.pointee = "Nothing to share" as NSString
        }
    }

    @objc func setKey() {
        let a = NSAlert()
        a.messageText = "claude.ai session key"
        a.informativeText = "Paste the value of the sessionKey cookie from claude.ai. It is stored in your Keychain and used only to list your recent chats."
        let f = NSSecureTextField(frame: NSRect(x: 0, y: 0, width: 300, height: 24))
        a.accessoryView = f
        a.addButton(withTitle: "Save"); a.addButton(withTitle: "Cancel")
        NSApp.activate(ignoringOtherApps: true)
        if a.runModal() == .alertFirstButtonReturn { Keychain.set(f.stringValue) }
    }

    @objc func askAccessibility() {
        let opts = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        _ = AXIsProcessTrustedWithOptions(opts)
    }
}

let app = NSApplication.shared
app.setActivationPolicy(.accessory)
let delegate = AppDelegate()
app.delegate = delegate
app.run()
