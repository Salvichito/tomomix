import StoreKit
import SwiftUI

/// Shown whenever a free user taps a premium-gated control (a second Tama,
/// archiving, Sync, an online invite, a color theme or app icon, No Logo, live translation,
/// fast-forward, photo/video capture, a points hack or a widget). Keep
/// this list, Settings' Premium footer and the Android PremiumDialog the
/// same: everything Premium unlocks. One flat unlock, no tiers — so this is just
/// the feature list plus a buy button and a restore button.
struct PaywallView: View {
    @Environment(PurchaseManager.self) private var purchases
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(alignment: .leading, spacing: 6) {
                        Label("Premium", systemImage: "star.fill")
                            .font(.title2.bold())
                            .foregroundStyle(.orange)
                        Text("Premium helps cover the costs of running and maintaining this app, while supporting its continued development. It's completely optional, but every bit of support helps. Thank you!")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                    .padding(.vertical, 4)
                }

                Section {
                    featureRow(
                        "More than one device",
                        subtitle: "Raise multiple classic pets at once.",
                        systemImage: "square.grid.2x2.fill"
                    )
                    featureRow(
                        "Archive",
                        subtitle: "Pause pets you're not playing and tuck them away, then bring them back anytime.",
                        systemImage: "archivebox.fill"
                    )
                    featureRow(
                        "Sync (Beta)",
                        subtitle: "Keep your pets on all your devices, and pick up where you left off on any of them.",
                        systemImage: "arrow.triangle.2.circlepath"
                    )
                    featureRow(
                        "Invite a Friend Online",
                        subtitle: "Connect your pet with a friend's over the internet.",
                        systemImage: "globe"
                    )
                    featureRow(
                        "Ambient Background & Colors",
                        subtitle: "Use your pet’s screen colors as a backdrop, or pick another color theme.",
                        systemImage: "sparkles"
                    )
                    featureRow(
                        "App Icons",
                        subtitle: "Choose another color for the app icon.",
                        systemImage: "app.badge.fill"
                    )
                    featureRow(
                        "Hide the Logo",
                        subtitle: "Clear the Tomomix logo off the play screen.",
                        systemImage: "eye.slash.fill"
                    )
                    featureRow(
                        "Live Translation",
                        subtitle: "Translate Japanese text on supported pet screens.",
                        systemImage: "character.bubble.fill"
                    )
                    featureRow(
                        "Fast-Forward",
                        subtitle: "Speed up time for your classic pets.",
                        systemImage: "forward.fill"
                    )
                    featureRow(
                        "Photos & Videos",
                        subtitle: "Take screenshots and record videos of classic pets.",
                        systemImage: "camera.fill"
                    )
                    featureRow(
                        "Points Hacks",
                        subtitle: "Set your Gotchi Points on supported models.",
                        systemImage: "plus.circle.fill"
                    )
                    featureRow(
                        "Widgets",
                        subtitle: "Home Screen snapshot of your classic pet. Lock Screen timer since you left the app.",
                        systemImage: "square.text.square.fill"
                    )
                } header: {
                    Text("Unlocks")
                }

                Section {
                    VStack(alignment: .leading, spacing: 4) {
                        purchaseButton
                        Text("No subscription")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                    Button("Restore Purchase") {
                        Task { await purchases.restore() }
                    }
                    .disabled(purchases.isWorking)
                } footer: {
                    if let errorMessage = purchases.errorMessage {
                        Text(errorMessage).foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("Tomomix Premium")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
            .task {
                if purchases.product == nil { await purchases.refresh() }
            }
            .onChange(of: purchases.isPremium) { _, isPremium in
                if isPremium { dismiss() }
            }
        }
    }

    private func featureRow(
        _ title: LocalizedStringKey,
        subtitle: LocalizedStringKey,
        systemImage: String
    ) -> some View {
        Label {
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                Text(subtitle)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        } icon: {
            Image(systemName: systemImage)
        }
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder
    private var purchaseButton: some View {
        if let product = purchases.product {
            Button {
                Task { await purchases.purchase() }
            } label: {
                HStack {
                    Text("Pay \(product.displayPrice) once")
                    if purchases.isWorking {
                        Spacer()
                        ProgressView()
                    }
                }
            }
            .disabled(purchases.isWorking)
        } else if purchases.isWorking {
            HStack {
                Text("Loading…")
                Spacer()
                ProgressView()
            }
        } else {
            Text("Couldn't load the price. Check your connection and try again.")
                .foregroundStyle(.secondary)
        }
    }
}
