# Claude Share (macOS)

Menu bar app that adds three things Mac-wide:

1. **Right-click > Services > Share with Claude** on selected text or an image. A panel opens at the pointer with New chat, your 10 latest chats, and "Show 5 more".
2. **Cmd+Shift+S** screenshot. Drag an area, or choose Window or Full screen. Then Copy, Save or Share with Claude. Nothing is written to disk unless you press Save.
3. **Ctrl+Option+C** copies the current selection and opens the same chat panel.

## Build (on the Mac, needs Xcode command line tools)

    cd mac/ClaudeShare
    ./build.sh
    mv ClaudeShare.app /Applications && open /Applications/ClaudeShare.app

## One-time setup

- **Screen Recording** permission (System Settings > Privacy & Security) for ClaudeShare, so screenshots are not blank.
- **Accessibility** permission (menu bar icon > Allow auto-paste), so the app can press Cmd+V in the chat for you. Without it, the content is on your clipboard and you paste yourself.
- Menu bar icon > **Set claude.ai session key**: paste the `sessionKey` cookie value from claude.ai (browser dev tools > Application > Cookies). This lists your recent chats. It uses an unofficial claude.ai endpoint, so it can break.
- If Share with Claude is missing from right-click, enable it in System Settings > Keyboard > Keyboard Shortcuts > Services.

## Limits

- macOS does not allow a custom flyout submenu in the system right-click menu. The Services entry opens the chat list as a panel right after you click it.
- Existing chats cannot be pre-filled by link. The app opens the chat and pastes.
- "Full page" capture, as in Edge, only makes sense inside a browser. Here you get Area, Window and Full screen.
- Cmd+Shift+S is registered system-wide, so the front app, Edge included, never receives it while this app runs. Edge's own setting is not needed.
