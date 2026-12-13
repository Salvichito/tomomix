import GameController
import SwiftUI

/// Settings → Controller (Android ControllerScreen): every action with the
/// buttons that do it, tap one to remap (press any button), and reset.
/// One profile per controller model; with several connected, a picker on
/// top chooses which one is shown. Pressing a button lights up the rows it
/// drives, so the screen doubles as a button test.
struct ControllerSettingsView: View {
    @ObservedObject private var mapping = ControllerMapping.shared
    @ObservedObject private var input = GamepadInput.shared
    @Environment(\.dismiss) private var dismiss

    @State private var chosen: ObjectIdentifier?
    @State private var listening: Listening?
    @State private var confirmReset = false
    @State private var toast: String?

    private struct Listening: Identifiable {
        let action: ControllerAction
        let slot: Int
        var id: String { "\(action.rawValue)-\(slot)" }
    }

    /// The one picked, else the one last pressed, else the first.
    private var controller: GCController? {
        let all = mapping.controllers
        if let chosen, let c = all.first(where: { ObjectIdentifier($0) == chosen }) { return c }
        if let last = input.lastController, all.contains(where: { $0 === last }) { return last }
        return all.first
    }

    var body: some View {
        Form {
            if let c = controller {
                content(c)
            }
        }
        .navigationTitle("Controller")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: mapping.controllers.isEmpty) { _, empty in if empty { dismiss() } }
        .sheet(item: $listening) { l in
            if let c = controller { listenSheet(l, c) }
        }
        .overlay(alignment: .bottom) {
            if let toast {
                Text(toast)
                    .font(.footnote.weight(.semibold))
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .background(.regularMaterial, in: Capsule())
                    .padding(.bottom, 24)
                    .transition(.opacity)
                    .task(id: toast) {
                        try? await Task.sleep(for: .seconds(3))
                        withAnimation { self.toast = nil }
                    }
            }
        }
    }

    @ViewBuilder
    private func content(_ c: GCController) -> some View {
        let _ = mapping.version
        let bindings = mapping.bindings(c)
        let live = input.lastController === c ? input.held : []
        Section {
            if mapping.controllers.count > 1 {
                Picker("Controller", selection: Binding(
                    get: { ObjectIdentifier(c) },
                    set: { chosen = $0 }
                )) {
                    ForEach(mapping.controllers, id: \.self) { other in
                        Text(mapping.name(other)).tag(ObjectIdentifier(other))
                    }
                }
            } else {
                Label(mapping.name(c), systemImage: "gamecontroller.fill")
            }
        } footer: {
            Text("Each controller keeps its own buttons. Press any button to see what it does.")
        }

        Section {
            ForEach(ControllerAction.allCases) { action in
                let ids = bindings[action] ?? []
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(action.title)
                        if let detail = action.detail {
                            Text(detail).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    Spacer(minLength: 8)
                    ForEach(0..<min(ids.count + 1, 2), id: \.self) { slot in
                        chip(slot < ids.count ? ids[slot] : nil, on: c) {
                            listening = Listening(action: action, slot: slot)
                        }
                    }
                }
                .listRowBackground(ids.contains(where: live.contains) ? Color.accentColor.opacity(0.18) : nil)
            }
        } header: {
            Text("Buttons")
        } footer: {
            Text("Tap a button, then press the one you want. A button does one thing: giving it to a new action takes it off the old one.")
        }

        Section {
            Button("Reset to Defaults", role: .destructive) { confirmReset = true }
        }
        .confirmationDialog("Reset \(mapping.name(c))?", isPresented: $confirmReset, titleVisibility: .visible) {
            Button("Reset", role: .destructive) { mapping.reset(c) }
        } message: {
            Text("Every action goes back to its default button.")
        }
    }

    private func chip(_ id: String?, on c: GCController, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 4) {
                if let id {
                    if let symbol = ControllerMapping.symbol(id, on: c) {
                        Image(systemName: symbol)
                    } else {
                        Text(ControllerMapping.label(id, on: c))
                    }
                } else {
                    Image(systemName: "plus")
                    Text("Add")
                }
            }
            .font(.subheadline.weight(.semibold))
            .padding(.horizontal, 10).padding(.vertical, 6)
            .background(Color.secondary.opacity(0.15), in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(id.map { ControllerMapping.label($0, on: c) } ?? String(localized: "Add a button"))
    }

    private func listenSheet(_ l: Listening, _ c: GCController) -> some View {
        let has = (mapping.bindings(c)[l.action] ?? []).count > l.slot
        return VStack(spacing: 16) {
            Image(systemName: "gamecontroller")
                .font(.system(size: 44))
                .foregroundStyle(.tint)
            Text(l.action.title).font(.headline)
            Text(l.slot == 0 ? String(localized: "Press the button you want to use.") : String(localized: "Press a second button for this, if you'd like one."))
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
            Text("Every button counts, B included. Stops waiting after 10 seconds.")
                .font(.caption)
                .foregroundStyle(.secondary)
            HStack {
                if has {
                    Button("Remove", role: .destructive) {
                        mapping.clear(c, action: l.action, slot: l.slot)
                        listening = nil
                    }
                }
                Button("Cancel") { listening = nil }
            }
            .buttonStyle(.bordered)
        }
        .padding(24)
        .presentationDetents([.height(290)])
        .onAppear {
            GamepadInput.shared.capture = { pressed, id in
                let moved = mapping.bind(pressed, action: l.action, slot: l.slot, input: id)
                if pressed !== c { chosen = ObjectIdentifier(pressed) }
                listening = nil
                if let moved {
                    withAnimation { toast = String(localized: "\(ControllerMapping.label(id, on: pressed)) moved from \(moved.title) to \(l.action.title)") }
                }
            }
        }
        .onDisappear { GamepadInput.shared.capture = nil }
        // Same as Android: only the on-screen buttons or the timeout cancel.
        .task(id: l.id) {
            try? await Task.sleep(for: .seconds(10))
            if !Task.isCancelled, listening?.id == l.id { listening = nil }
        }
        .interactiveDismissDisabled()
    }
}
