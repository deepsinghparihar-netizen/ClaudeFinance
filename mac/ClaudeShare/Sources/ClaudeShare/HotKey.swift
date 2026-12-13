import Carbon.HIToolbox

/// System-wide hotkey. Carbon hotkeys are delivered before the frontmost app
/// sees the key, so this also stops Edge from reacting to the same shortcut.
final class HotKey {
    private var ref: EventHotKeyRef?
    private static var handlers: [UInt32: () -> Void] = [:]
    private static var nextID: UInt32 = 1
    private static var installed = false

    init(keyCode: Int, modifiers: Int, handler: @escaping () -> Void) {
        HotKey.installHandlerOnce()
        let id = HotKey.nextID
        HotKey.nextID += 1
        HotKey.handlers[id] = handler
        let hkID = EventHotKeyID(signature: OSType(0x43534852), id: id)
        RegisterEventHotKey(UInt32(keyCode), UInt32(modifiers), hkID,
                            GetApplicationEventTarget(), 0, &ref)
    }

    private static func installHandlerOnce() {
        guard !installed else { return }
        installed = true
        var spec = EventTypeSpec(eventClass: OSType(kEventClassKeyboard),
                                 eventKind: UInt32(kEventHotKeyPressed))
        InstallEventHandler(GetApplicationEventTarget(), { _, event, _ -> OSStatus in
            var hk = EventHotKeyID()
            GetEventParameter(event, EventParamName(kEventParamDirectObject),
                              EventParamType(typeEventHotKeyID), nil,
                              MemoryLayout<EventHotKeyID>.size, nil, &hk)
            DispatchQueue.main.async { HotKey.handlers[hk.id]?() }
            return noErr
        }, 1, &spec, nil, nil)
    }
}
