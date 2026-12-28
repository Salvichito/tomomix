import SwiftUI
import TamaCore

/// Friends' ties to the play screen, kept out of TamaGalleryView: when the
/// player is online and with which Tama, the sheet, and an accepted
/// invitation turning into a connection.
struct FriendsOnGallery: ViewModifier {
    @Binding var showing: Bool
    let current: TamaDevice?
    let nearby: NearbyLinkSession
    let online: OnlineLinkSession
    /// Friends wants the screen, or an invitation was accepted.
    let onOpen: () -> Void
    let onLink: (FriendsManager.LinkStep) -> Void
    /// The badge under a connected Tama was tapped (LinkBadge).
    let onCard: () -> Void

    @State private var friends = FriendsManager.shared
    @State private var friendScreen = FriendScreen.shared
    @Environment(\.scenePhase) private var scenePhase

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: $showing) { FriendsView(current: current) }
            .onChange(of: scenePhase, initial: true) { _, phase in
                switch phase {
                case .active:
                    friends.appOpened()
                    openForLink(phase)
                case .background: friends.appLeft()
                default: break
                }
            }
            .onChange(of: current?.modelID, initial: true) { _, model in friends.pageShown(model) }
            // A connection moves to the Tama the player settles on, not to
            // those swiped past.
            .task(id: current?.id) {
                try? await Task.sleep(for: .seconds(1.5))
                guard !Task.isCancelled, let current else { return }
                nearby.pageShown(current)
                online.pageShown(current)
            }
            .onChange(of: GalleryViewModel.shared.ownedDevices.map(\.id)) { friends.tellToys() }
            .onChange(of: nearby.isConnected || online.isLinked, initial: true) { _, busy in friends.connected(busy) }
            .onChange(of: friends.link) { _, step in
                guard let step else { return }
                friends.link = nil
                onLink(step)
            }
            .onChange(of: online.phase) { _, phase in
                guard case .waitingForFriend(let code) = phase, let invite = online.friendInvite else { return }
                Task { await friends.opened(room: code, for: invite) }
            }
            .onChange(of: friendScreen.wantsCard) { _, wanted in
                guard wanted else { return }
                friendScreen.wantsCard = false
                onCard()
            }
            .onChange(of: friends.pendingNumber) { openForLink(scenePhase) }
    }

    /// A friend link opened the app. The link comes before the app is in
    /// front, too early for a sheet, so it waits for that.
    private func openForLink(_ phase: ScenePhase) {
        if phase == .active, friends.pendingNumber != nil, !showing { onOpen() }
    }
}
