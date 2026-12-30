import SwiftUI
import TamaCore

/// Under a connected Tama's screen: who it is connected to, or that the
/// connection dropped and is being picked up again. The eye, at the
/// end, shows or hides the friend's toy below; the rest opens the
/// connection card (NearbyLinkView). While both players can move the
/// connection to another toy it is on every page (FriendScreen.isEverywhere).
struct LinkBadge: View {
    /// This page's toy is the connected one.
    var isConnectedToy = false

    @State private var friend = FriendScreen.shared
    @Environment(\.playLayout) private var playLayout

    private var isLost: Bool { friend.isLost }

    var body: some View {
        if let name = friend.peerName, isConnectedToy || friend.isEverywhere { linked(to: name) }
    }

    private func linked(to name: String) -> some View {
        let open = friend.shown && !isLost && !playLayout.compactForBrowser
        return VStack(spacing: 8) {
            badge(isLost ? "Reconnecting to \(name)…" : friend.isWaiting ? "Connecting to \(name)…" : "Connected to \(name)")
            if open {
                FriendScreenPanel(friend: friend)
                    .transition(.scale(scale: 0.9, anchor: .top).combined(with: .opacity))
            }
        }
        .preference(key: FriendPanelKey.self, value: open)
        .animation(.snappy(duration: 0.25), value: open)
    }

    private func badge(_ text: LocalizedStringKey) -> some View {
        HStack(spacing: 0) {
            Button { friend.wantsCard = true } label: {
                Label(text, systemImage: "antenna.radiowaves.left.and.right")
                    .lineLimit(1)
                    .padding(.leading, 12)
                    .padding(.trailing, isLost ? 12 : 9)
                    .padding(.vertical, 6)
                    .contentShape(Rectangle())
            }
            .accessibilityHint("Shows the connection")
            if !isLost {
                Rectangle().fill(.white.opacity(0.5)).frame(width: 1, height: 14)
                Button { friend.toggle() } label: {
                    // The same width in both states.
                    ZStack {
                        Image(systemName: "eye.fill").opacity(friend.shown ? 1 : 0)
                        Image(systemName: "eye.slash.fill").opacity(friend.shown ? 0 : 1)
                    }
                    .padding(.leading, 10)
                    .padding(.trailing, 13)
                    .padding(.vertical, 6)
                    .contentShape(Rectangle())
                }
                .accessibilityLabel(friend.shown ? Text("Hide Friend's Screen") : Text("Show Friend's Screen"))
            }
        }
        .buttonStyle(.plain)
        .font(.caption.weight(.semibold))
        .foregroundStyle(.white)
        .background((isLost || friend.isWaiting ? Color.orange : .green).opacity(0.85), in: Capsule())
        .transition(.opacity)
    }
}

/// The friend's toy, small, with what they just said on its corner, and the
/// words to say back.
private struct FriendScreenPanel: View {
    let friend: FriendScreen
    @State private var said: Int?
    @State private var saidCount = 0

    static let width: CGFloat = 300
    private static let side: CGFloat = 92

    /// The note takes its room from the gaps, so that the pet doesn't move.
    private var cantConnect: Bool { !friend.fits && !friend.friendIsOld }

    var body: some View {
        HStack(spacing: 12) {
            if let toy = friend.local {
                Button {
                    withAnimation { GalleryViewModel.shared.selectedPage = toy.id }
                } label: { screen }
                    .buttonStyle(.plain)
                    .accessibilityHint("Tap its screen to play it.")
            } else {
                screen
            }
            VStack(alignment: .leading, spacing: cantConnect ? 3 : 6) {
                HStack(spacing: 4) {
                    VStack(alignment: .leading, spacing: 0) {
                        Text(friend.title)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                            .frame(height: cantConnect ? 16 : nil)
                        if cantConnect {
                            Text("Devices don't match")
                                .font(.system(size: 11, weight: .bold))
                                .foregroundStyle(Color.noMatch)
                                .lineLimit(1)
                                .minimumScaleFactor(0.7)
                                .frame(height: 12)
                        }
                    }
                    Spacer(minLength: 0)
                    Button { friend.wantsCard = true } label: {
                        Image(systemName: "questionmark.circle.fill")
                            .font(.system(size: 20))
                            .symbolRenderingMode(.hierarchical)
                            .foregroundStyle(.secondary)
                            .contentShape(Rectangle().inset(by: -8))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("What to do now")
                }
                if let toy = friend.local, friend.localHasButtons {
                    SmallButtons(device: toy)
                        .disabled(friend.isWaiting)
                        .id(toy.id)
                } else if friend.local != nil {
                    Text("Tap its screen to play it.")
                        .font(.caption)
                        .fixedSize(horizontal: false, vertical: true)
                } else if friend.friendIsOld {
                    Text("Your friend needs the latest Tomomix to share screens and words.")
                        .font(.caption)
                        .fixedSize(horizontal: false, vertical: true)
                } else {
                    words
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(8)
        .frame(width: Self.width)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }

    private var screen: some View {
        ZStack {
            Color.primary.opacity(0.08)
            if let picture = friend.picture {
                Image(uiImage: picture)
                    .resizable()
                    .interpolation(.none)
                    .scaledToFit()
            } else if friend.friendCamera {
                Image(systemName: "camera.fill").foregroundStyle(.secondary)
            } else if friend.friendIsOld {
                Image(systemName: "eye.slash.fill").foregroundStyle(.secondary)
            } else {
                ProgressView()
            }
        }
        .frame(width: Self.side, height: Self.side)
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .accessibilityElement()
        .accessibilityLabel(friend.local.map { Text($0.title) }
                            ?? (friend.friendCamera ? Text("Hidden because of the camera") : Text("Friend's screen")))
        .overlay(alignment: .topTrailing) {
            if let word = friend.word {
                Text(FriendScreen.words[word])
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(Color(white: 0.1))
                    .lineLimit(1)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .padding(.bottom, SpeechBubble.tail)
                    .background {
                        SpeechBubble().fill(.white).shadow(color: .black.opacity(0.25), radius: 2, y: 1)
                        SpeechBubble().stroke(.black.opacity(0.2), lineWidth: 0.5)
                    }
                    .fixedSize()
                    .offset(x: 10, y: -12)
                    .transition(.scale.combined(with: .opacity))
            }
        }
        .animation(.bouncy(duration: 0.3), value: friend.word)
    }

    private var words: some View {
        Grid(horizontalSpacing: 5, verticalSpacing: cantConnect ? 3 : 6) {
            ForEach([0, 3], id: \.self) { row in
                GridRow {
                    ForEach(row..<row + 3, id: \.self) { index in
                        Button {
                            friend.send(word: index)
                            said = index
                            saidCount += 1
                        } label: {
                            Text(FriendScreen.words[index])
                                .font(.caption.weight(.semibold))
                                .lineLimit(1)
                                .minimumScaleFactor(0.6)
                                .padding(.horizontal, 4)
                                .frame(maxWidth: .infinity)
                                .frame(height: 29)
                                .foregroundStyle(said == index ? Color.white : .primary)
                                .background(said == index ? Color.accentColor : Color.primary.opacity(0.08), in: Capsule())
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        .sensoryFeedback(.selection, trigger: saidCount)
        // Lit for a moment: it was sent.
        .task(id: saidCount) {
            try? await Task.sleep(for: .seconds(1))
            if !Task.isCancelled { said = nil }
        }
    }
}

/// This phone's other toy played from the card, without leaving the one on
/// screen (Android SmallButtons). Flat on purpose, to tell them from the
/// page's own buttons.
private struct SmallButtons: View {
    let device: TamaDevice
    /// Read only to redraw when any device's colors change.
    @AppStorage(AppSettings.Keys.buttonColorChanges) private var colorChanges = 0
    @Environment(PurchaseManager.self) private var purchases

    private func tint(_ button: InputController.Button) -> Color? {
        _ = colorChanges
        return purchases.isPremium ? ButtonColor.storedColor(for: button, deviceID: device.id) : nil
    }

    var body: some View {
        HStack(spacing: 12) {
            ForEach([InputController.Button.a, .b, .c], id: \.self) { button in
                SmallButton(button: button, title: device.title, tint: tint(button))
            }
        }
    }
}

private struct SmallButton: View {
    let button: InputController.Button
    let title: String
    let tint: Color?
    @AppStorage(AppSettings.Keys.hapticsEnabled) private var hapticsEnabled = true
    @Environment(\.isEnabled) private var isEnabled
    /// The toy that got the press, so that it also gets the release.
    @State private var held: (any LinkableToy)?

    /// For VoiceOver only.
    private var letter: String { button == .a ? "A" : button == .b ? "B" : "C" }

    var body: some View {
        Color.clear
            .frame(width: 46, height: 46)
            .background(tint ?? Color.primary.opacity(0.12), in: Circle())
            .contentShape(Circle())
            .opacity(isEnabled ? 1 : 0.45)
            .scaleEffect(held != nil ? 0.88 : 1)
            .animation(.easeOut(duration: 0.08), value: held != nil)
            .sensoryFeedback(trigger: held != nil) { _, new in
                hapticsEnabled && new ? .impact(weight: .light) : nil
            }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in press() }
                    .onEnded { _ in release() }
            )
            // The card went away under the finger.
            .onDisappear { release() }
            .onChange(of: isEnabled) { release() }
            .accessibilityElement()
            .accessibilityLabel(Text(verbatim: "\(title), \(letter)"))
            .accessibilityAddTraits(.isButton)
            .accessibilityAction {
                guard isEnabled else { return }
                press()
                release()
            }
    }

    private func press() {
        guard held == nil, let toy = FriendScreen.shared.localToy else { return }
        held = toy
        FriendsManager.shared.touched()
        toy.watchPress(button)
    }

    private func release() {
        held?.watchRelease(button)
        held = nil
    }
}

extension Color {
    /// "Devices don't match": orange that reads well on light and dark (Android noMatchColor).
    static let noMatch = Color(uiColor: UIColor {
        $0.userInterfaceStyle == .dark ? UIColor(red: 1, green: 0.624, blue: 0.039, alpha: 1)
            : UIColor(red: 0.659, green: 0.29, blue: 0, alpha: 1)
    })
}

/// A speech bubble whose tail, at the bottom left, points at the friend's toy.
private struct SpeechBubble: Shape {
    static let tail: CGFloat = 7

    func path(in r: CGRect) -> Path {
        let body = CGRect(x: r.minX, y: r.minY, width: r.width, height: r.height - Self.tail)
        var tail = Path()
        tail.move(to: CGPoint(x: r.minX + 11, y: body.maxY - 3))
        tail.addLine(to: CGPoint(x: r.minX + 9, y: r.maxY))
        tail.addLine(to: CGPoint(x: r.minX + 22, y: body.maxY - 3))
        tail.closeSubpath()
        return Path(roundedRect: body, cornerRadius: 10, style: .continuous).union(tail)
    }
}

/// Tells PlayPageStack that the friend's screen is open under this Tama, so
/// it makes room.
struct FriendPanelKey: PreferenceKey {
    static let defaultValue = false
    static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
}
