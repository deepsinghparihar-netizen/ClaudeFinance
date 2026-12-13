import AppKit
import SwiftUI

final class PickerPanel: NSPanel {
    override var canBecomeKey: Bool { true }
    override func cancelOperation(_ sender: Any?) { close() }
}

final class ChatPicker {
    static var current: PickerPanel?

    /// Shows "New chat", the 10 latest chats, and a button for 5 more.
    static func show(_ payload: SharePayload, near point: NSPoint = NSEvent.mouseLocation,
                     onDone: (() -> Void)? = nil) {
        current?.close()
        let panel = PickerPanel(contentRect: NSRect(x: 0, y: 0, width: 340, height: 420),
                                styleMask: [.borderless, .nonactivatingPanel],
                                backing: .buffered, defer: false)
        panel.level = .popUpMenu
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.hidesOnDeactivate = false
        let close = { panel.close(); current = nil }
        panel.contentView = NSHostingView(rootView: PickerView(payload: payload) { id in
            close()
            Sender.send(payload, chatID: id)
            onDone?()
        })
        var origin = NSPoint(x: point.x + 8, y: point.y - 420)
        if let s = NSScreen.screens.first(where: { $0.frame.contains(point) }) {
            origin.x = min(max(origin.x, s.visibleFrame.minX), s.visibleFrame.maxX - 340)
            origin.y = min(max(origin.y, s.visibleFrame.minY), s.visibleFrame.maxY - 420)
        }
        panel.setFrameOrigin(origin)
        current = panel
        NSApp.activate(ignoringOtherApps: true)
        panel.makeKeyAndOrderFront(nil)
    }
}

struct PickerView: View {
    let payload: SharePayload
    let choose: (String?) -> Void
    @State private var chats: [Chat] = []
    @State private var loading = true
    @State private var showMore = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Share with Claude").font(.headline).padding(12)
            Divider()
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    row("New chat", icon: "plus.bubble") { choose(nil) }
                    ForEach(chats.prefix(showMore ? 15 : 10)) { c in
                        row(c.title, icon: "bubble.left") { choose(c.uuid) }
                    }
                    if chats.count > 10 && !showMore {
                        row("Show 5 more", icon: "chevron.down") { showMore = true }
                    }
                    if loading {
                        ProgressView().padding(12)
                    } else if chats.isEmpty {
                        Text("No chats loaded. Add your session key from the menu bar icon.")
                            .font(.caption).foregroundColor(.secondary).padding(12)
                    }
                }
            }
        }
        .frame(width: 340, height: 420)
        .background(.regularMaterial)
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .task {
            chats = await ChatStore.shared.recent()
            loading = false
        }
    }

    private func row(_ title: String, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Image(systemName: icon).frame(width: 20)
                Text(title).lineLimit(1).truncationMode(.tail)
                Spacer()
            }
            .padding(.horizontal, 12).padding(.vertical, 8)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}
