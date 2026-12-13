import AppKit
import SwiftUI

/// Cmd+Shift+S flow: pick area / window / full screen, then Copy, Save or Share.
/// Nothing is written to disk unless you press Save.
final class ScreenshotController {
    static let shared = ScreenshotController()
    private var overlays: [NSWindow] = []
    private var toolbar: NSPanel?
    private var actionPanel: NSPanel?

    func start() {
        guard overlays.isEmpty else { return }
        for screen in NSScreen.screens {
            let w = OverlayWindow(screen: screen)
            let v = SelectionView(frame: NSRect(origin: .zero, size: screen.frame.size))
            v.onSelect = { [weak self] rect in self?.captureArea(rect, on: screen) }
            v.onCancel = { [weak self] in self?.endSelection() }
            w.contentView = v
            w.makeKeyAndOrderFront(nil)
            overlays.append(w)
        }
        showToolbar()
        NSApp.activate(ignoringOtherApps: true)
    }

    private func showToolbar() {
        let p = NSPanel(contentRect: NSRect(x: 0, y: 0, width: 360, height: 44),
                        styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        p.level = NSWindow.Level(rawValue: NSWindow.Level.screenSaver.rawValue + 1)
        p.backgroundColor = .clear
        p.contentView = NSHostingView(rootView: ToolbarView(
            window: { [weak self] in self?.captureWindow() },
            full: { [weak self] in self?.captureFull() },
            cancel: { [weak self] in self?.endSelection() }))
        if let s = NSScreen.main {
            p.setFrameOrigin(NSPoint(x: s.frame.midX - 180, y: s.frame.maxY - 90))
        }
        p.orderFront(nil)
        toolbar = p
    }

    private func endSelection() {
        overlays.forEach { $0.close() }
        overlays = []
        toolbar?.close()
        toolbar = nil
    }

    private func captureArea(_ r: NSRect, on screen: NSScreen) {
        let mainH = NSScreen.screens[0].frame.height
        let x = screen.frame.minX + r.minX
        let y = mainH - (screen.frame.minY + r.maxY)
        run(["-x", "-R", "\(Int(x)),\(Int(y)),\(Int(r.width)),\(Int(r.height))"])
    }

    private func captureFull() {
        let screen = NSScreen.screens.first { $0.frame.contains(NSEvent.mouseLocation) } ?? NSScreen.main!
        captureArea(NSRect(origin: .zero, size: screen.frame.size), on: screen)
    }

    private func captureWindow() { run(["-x", "-i", "-w"]) }

    private func run(_ args: [String]) {
        endSelection()
        let file = NSTemporaryDirectory() + UUID().uuidString + ".png"
        DispatchQueue.global().asyncAfter(deadline: .now() + 0.2) {
            let p = Process()
            p.executableURL = URL(fileURLWithPath: "/usr/sbin/screencapture")
            p.arguments = args + [file]
            try? p.run()
            p.waitUntilExit()
            let img = NSImage(contentsOfFile: file)
            try? FileManager.default.removeItem(atPath: file)   // never left on disk
            DispatchQueue.main.async { if let img { self.showActions(img) } }
        }
    }

    private func showActions(_ image: NSImage) {
        actionPanel?.close()
        let p = PickerPanel(contentRect: NSRect(x: 0, y: 0, width: 400, height: 330),
                            styleMask: [.titled, .closable, .utilityWindow], backing: .buffered, defer: false)
        p.title = "Screenshot"
        p.level = .floating
        let close = { [weak self] in self?.actionPanel?.close(); self?.actionPanel = nil }
        p.contentView = NSHostingView(rootView: ActionView(
            image: image,
            copy: { NSPasteboard.general.clearContents(); NSPasteboard.general.writeObjects([image]); close() },
            save: { [weak self] in self?.save(image); close() },
            share: { [weak p] in
                ChatPicker.show(.image(image), near: p?.frame.origin ?? NSEvent.mouseLocation) { close() }
            },
            dismiss: close))
        p.center()
        NSApp.activate(ignoringOtherApps: true)
        p.makeKeyAndOrderFront(nil)
        actionPanel = p
    }

    private func save(_ image: NSImage) {
        let sp = NSSavePanel()
        sp.allowedContentTypes = [.png]
        sp.nameFieldStringValue = "Screenshot.png"
        guard sp.runModal() == .OK, let url = sp.url,
              let tiff = image.tiffRepresentation,
              let png = NSBitmapImageRep(data: tiff)?.representation(using: .png, properties: [:])
        else { return }
        try? png.write(to: url)
    }
}

final class OverlayWindow: NSWindow {
    init(screen: NSScreen) {
        super.init(contentRect: screen.frame, styleMask: .borderless, backing: .buffered, defer: false)
        level = .screenSaver
        backgroundColor = NSColor.black.withAlphaComponent(0.25)
        isOpaque = false
        ignoresMouseEvents = false
    }
    override var canBecomeKey: Bool { true }
}

final class SelectionView: NSView {
    var onSelect: ((NSRect) -> Void)?
    var onCancel: (() -> Void)?
    private var start: NSPoint?
    private var rect: NSRect = .zero

    override var acceptsFirstResponder: Bool { true }
    override func viewDidMoveToWindow() { window?.makeFirstResponder(self) }
    override func resetCursorRects() { addCursorRect(bounds, cursor: .crosshair) }
    override func keyDown(with e: NSEvent) { if e.keyCode == 53 { onCancel?() } }
    override func mouseDown(with e: NSEvent) { start = convert(e.locationInWindow, from: nil); rect = .zero }
    override func mouseDragged(with e: NSEvent) {
        guard let s = start else { return }
        let p = convert(e.locationInWindow, from: nil)
        rect = NSRect(x: min(s.x, p.x), y: min(s.y, p.y), width: abs(s.x - p.x), height: abs(s.y - p.y))
        needsDisplay = true
    }
    override func mouseUp(with e: NSEvent) {
        if rect.width > 4 && rect.height > 4 { onSelect?(rect) } else { rect = .zero; needsDisplay = true }
    }
    override func draw(_ dirtyRect: NSRect) {
        guard rect != .zero else { return }
        NSColor.clear.setFill()
        rect.fill(using: .copy)
        NSColor.white.setStroke()
        let path = NSBezierPath(rect: rect)
        path.lineWidth = 1.5
        path.stroke()
    }
}

struct ToolbarView: View {
    let window: () -> Void, full: () -> Void, cancel: () -> Void
    var body: some View {
        HStack(spacing: 12) {
            Text("Drag to select an area").font(.callout)
            Divider().frame(height: 18)
            Button("Window", action: window)
            Button("Full screen", action: full)
            Button("Cancel", action: cancel)
        }
        .padding(.horizontal, 14).padding(.vertical, 10)
        .background(.regularMaterial)
        .clipShape(Capsule())
    }
}

struct ActionView: View {
    let image: NSImage
    let copy: () -> Void, save: () -> Void, share: () -> Void, dismiss: () -> Void
    var body: some View {
        VStack(spacing: 12) {
            Image(nsImage: image).resizable().scaledToFit()
                .frame(maxWidth: 376, maxHeight: 230)
                .border(Color.secondary.opacity(0.4))
            HStack {
                Button("Copy", action: copy)
                Button("Save…", action: save)
                Button("Share with Claude", action: share).keyboardShortcut(.defaultAction)
                Button("Discard", action: dismiss)
            }
        }
        .padding(12)
    }
}
