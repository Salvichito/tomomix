import SwiftUI

/// Under a connected Tama's screen: who it is connected to, or that the
/// connection dropped and is being picked up again. The screens part, at the
/// end, shows or hides the friend's toy below; the rest opens the
/// connection card (NearbyLinkView).
struct LinkBadge: View {
    let peerName: String
    let isLost: Bool

    @State private var friend = FriendScreen.shared
    @Environment(\.playLayout) private var playLayout

    private var text: LocalizedStringKey {
        isLost ? "Reconnecting to \(peerName)…" : "Connected to \(peerName)"
    }

    var body: some View {
        let open = friend.shown && !isLost && !playLayout.compactForBrowser
        VStack(spacing: 8) {
            badge
            if open {
                FriendScreenPanel(friend: friend)
                    .transition(.scale(scale: 0.9, anchor: .top).combined(with: .opacity))
            }
        }
        .preference(key: FriendPanelKey.self, value: open)
        .animation(.snappy(duration: 0.25), value: open)
    }

    private var badge: some View {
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
                    Image(systemName: friend.shown ? "rectangle.on.rectangle.fill" : "rectangle.on.rectangle")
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
        .background((isLost ? Color.orange : .green).opacity(0.85), in: Capsule())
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

    var body: some View {
        HStack(spacing: 12) {
            screen
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 4) {
                    Group {
                        if let name = friend.friendName { Text("\(name)'s screen") } else { Text("Friend's screen") }
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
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
                if friend.friendIsOld {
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
                Image(systemName: "rectangle.on.rectangle.slash").foregroundStyle(.secondary)
            } else {
                ProgressView()
            }
        }
        .frame(width: Self.side, height: Self.side)
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .accessibilityElement()
        .accessibilityLabel(friend.friendCamera ? Text("Hidden because of the camera") : Text("Friend's screen"))
        .overlay(alignment: .topTrailing) {
            if let word = friend.word {
                Text(FriendScreen.words[word])
                    .font(.caption.weight(.bold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(.green, in: Capsule())
                    .fixedSize()
                    .offset(x: 10, y: -12)
                    .transition(.scale.combined(with: .opacity))
            }
        }
        .animation(.bouncy(duration: 0.3), value: friend.word)
        .onChange(of: friend.word) { _, word in
            if let word { AccessibilityNotification.Announcement(FriendScreen.words[word]).post() }
        }
    }

    private var words: some View {
        Grid(horizontalSpacing: 5, verticalSpacing: 6) {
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
                                .background(said == index ? Color.green : Color.primary.opacity(0.08), in: Capsule())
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

/// Tells PlayPageStack that the friend's screen is open under this Tama, so
/// it makes room.
struct FriendPanelKey: PreferenceKey {
    static let defaultValue = false
    static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
}
