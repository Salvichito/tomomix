import SwiftUI

/// A speech-bubble callout for showing the on-device translation above the
/// LCD — floats over the page via an overlay rather than taking up layout
/// space, so it never shifts the device title or ButtonPad position while
/// playing. Tap anywhere on it to dismiss early; TamaPageView also
/// auto-dismisses it after a few seconds unread.
struct TranslationBubble: View {
    let text: String
    /// A failure reason rather than a translation — shown dimmer with a
    /// small warning mark so it doesn't read as what the screen says.
    var isError = false
    let onDismiss: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            Label {
                Text(text)
            } icon: {
                if isError { Image(systemName: "exclamationmark.triangle") }
            }
                .labelStyle(BubbleLabelStyle(showsIcon: isError))
                .font(.system(size: 15, weight: .medium, design: .rounded))
                .multilineTextAlignment(.center)
                .foregroundStyle(isError ? .secondary : .primary)
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                .shadow(color: .black.opacity(0.15), radius: 8, y: 3)

            BubbleTail()
                .fill(.regularMaterial)
                .frame(width: 16, height: 8)
        }
        .frame(maxWidth: 240)
        .contentShape(Rectangle())
        .onTapGesture { onDismiss() }
    }
}

private struct BubbleLabelStyle: LabelStyle {
    let showsIcon: Bool
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 6) {
            if showsIcon { configuration.icon }
            configuration.title
        }
    }
}

private struct BubbleTail: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.minX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
        path.closeSubpath()
        return path
    }
}

/// Live translation for the models whose view model has none of its own:
/// first-gen and Digimon, Uratama, m!x and Smart. One at a time, for the
/// whole gallery (Android LiveTranslation).
@MainActor @Observable
final class ScreenTranslation {
    static let shared = ScreenTranslation()

    struct Bubble: Equatable {
        let deviceID: String
        let text: String
        let isError: Bool
        let id = UUID()
    }

    private(set) var bubble: Bubble?
    private(set) var isTranslating = false

    /// One tap reads `image`, the screen as it is right now, once.
    @available(iOS 27.0, *)
    func translate(_ image: CGImage?, picture: ScreenPicture, deviceID: String) {
        guard !isTranslating, let image else { return }
        isTranslating = true
        let cloudAPIKey = AppSettings.liveTranslationUsesCloud ? KeychainStore.read() : nil
        // Detached: the model call runs on the calling thread (see
        // PlayViewModel.runTranslation).
        Task.detached {
            let text: String?
            let isError: Bool
            if let cloudAPIKey, !cloudAPIKey.isEmpty {
                switch await CloudTranslator.translate(image, apiKey: cloudAPIKey, picture: picture) {
                case .success(let translated): text = translated; isError = false
                case .failure(let error): text = error.message; isError = true
                }
            } else {
                text = await ScreenTranslator.translate(image, picture: picture)
                isError = false
            }
            await MainActor.run {
                self.isTranslating = false
                self.bubble = text.map { Bubble(deviceID: deviceID, text: $0, isError: isError) }
            }
        }
    }

    func dismiss() { bubble = nil }
}

extension View {
    /// ScreenTranslation's bubble above this device's screen, gone by
    /// itself after 5 seconds (same place and timing as TamaPageView's).
    func screenTranslationBubble(deviceID: String) -> some View {
        modifier(ScreenTranslationBubble(deviceID: deviceID))
    }
}

private struct ScreenTranslationBubble: ViewModifier {
    let deviceID: String

    func body(content: Content) -> some View {
        let translation = ScreenTranslation.shared
        let bubble = translation.bubble.flatMap { $0.deviceID == deviceID ? $0 : nil }
        content
            .overlay(alignment: .top) {
                if let bubble {
                    TranslationBubble(text: bubble.text, isError: bubble.isError) { translation.dismiss() }
                        .offset(y: -64)
                        .task(id: bubble.id) {
                            guard (try? await Task.sleep(for: .seconds(5))) != nil else { return }
                            translation.dismiss()
                        }
                        .transition(.scale(scale: 0.85, anchor: .bottom).combined(with: .opacity))
                        .zIndex(1)
                }
            }
            .animation(.spring(response: 0.35, dampingFraction: 0.8), value: bubble)
    }
}
