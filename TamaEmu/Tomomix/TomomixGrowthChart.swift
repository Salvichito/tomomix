import SwiftUI

/// Tomomix Settings > Growth Chart: every character and how to get it, as
/// dark shapes until each is tapped. The mistake counts are read from
/// TomoRules, so the chart always matches how the tomomix really grows.
struct TomoGrowthChartView: View {
    /// The characters turned over so far, kept for the next visit.
    @AppStorage("tomomix.chartRevealed") private var revealedRaw = ""
    @ScaledMetric(relativeTo: .caption) private var badgeHeight: CGFloat = 22

    private static let tiers: [[TomoCharacter]] = [
        [.adult1A, .adult1B, .adult1C, .adult1D],
        [.adult2A, .adult2B, .adult2C, .adult2D],
        [.adult3A, .adult3B, .adult3C, .adult3D],
    ]

    private var revealed: Set<String> {
        Set(revealedRaw.split(separator: ",").map(String.init))
    }

    private var allRevealed: Bool { revealed.count == TomoCharacter.allCases.count }

    var body: some View {
        Form {
            Section {
                Text("Tap a silhouette to see who it is.")
                Button(allRevealed ? String(localized: "Hide All") : String(localized: "Reveal All")) {
                    withAnimation { save(allRevealed ? [] : Set(TomoCharacter.allCases.map(\.rawValue))) }
                }
            }

            Section {
                row([.baby]) { _ in nil }
            } header: {
                Text("Baby")
            } footer: {
                Text("Hatches from every star. Grows up after about 1 hour.")
            }

            Section {
                row([.childGood, .childBad], needs: String(localized: "Care mistakes as a baby")) { c in
                    Self.counts { TomoRules.child(careMistakes: $0) == c }
                }
            } header: {
                Text("Child")
            } footer: {
                Text("Grows up after about 1 day.")
            }

            Section {
                row([.teenExcellent, .teenGood, .teenBad], needs: String(localized: "Care mistakes as a child")) { c in
                    Self.counts { TomoRules.teen(careMistakes: $0) == c }
                }
            } header: {
                Text("Teen")
            } footer: {
                Text("Grows up after 1 to 1½ days.")
            }

            Section {
                ForEach(Self.tiers, id: \.self) { tier in
                    let care = Self.care(of: tier)
                    VStack(spacing: 14) {
                        HStack {
                            Text("Care mistakes as a teen").font(.subheadline.weight(.semibold))
                            Spacer()
                            badge(Self.counts { TomoRules.adult(careMistakes: $0, disciplineMistakes: 0) == tier[0] })
                        }
                        .accessibilityElement(children: .combine)
                        row(tier, needs: String(localized: "Discipline mistakes as a teen")) { c in
                            Self.counts { TomoRules.adult(careMistakes: care, disciplineMistakes: $0) == c }
                        }
                    }
                }
            } header: {
                Text("Adult")
            }

            Section("How It Works") {
                Text("Any child can become any teen, and any teen can become any adult. Mistakes start again from zero each time it grows up.")
                Text("Care mistake: a hunger or happiness call left unanswered for \(TomoCareSettings.paced(TomoRules.careDeadline)) minutes, or the light left on for \(TomoRules.bedtimeDeadline) minutes after it falls asleep.")
                Text("Discipline mistake: misbehavior left without discipline for \(TomoCareSettings.paced(TomoRules.disciplineDeadline)) minutes.")
                Text("It never grows up while it's asleep. If its time comes at night, it waits until it wakes up.")
            }
        }
        .navigationTitle("Growth Chart")
        .navigationBarTitleDisplayMode(.inline)
    }

    /// The fewest care mistakes that lead to this group of adults.
    private static func care(of tier: [TomoCharacter]) -> Int {
        (0...TomoRules.mistakeCap).first { tier.contains(TomoRules.adult(careMistakes: $0, disciplineMistakes: 0)) } ?? 0
    }

    /// The mistake counts that fit a rule, as "0", "3–5" or "6+".
    private static func counts(_ fits: (Int) -> Bool) -> String {
        let all = (0...TomoRules.mistakeCap).filter(fits)
        guard let low = all.first, let high = all.last else { return "" }
        if high == TomoRules.mistakeCap { return "\(low)+" }
        return low == high ? "\(low)" : "\(low)–\(high)"
    }

    /// Characters side by side, each over the mistakes it takes, and under
    /// them what's being counted.
    private func row(_ characters: [TomoCharacter], needs: String? = nil,
                     count: @escaping (TomoCharacter) -> String?) -> some View {
        VStack(spacing: 8) {
            HStack(alignment: .top, spacing: 8) {
                ForEach(characters, id: \.self) { c in
                    cell(c, count: count(c), needs: needs)
                }
            }
            if let needs {
                Text(verbatim: needs)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 6)
    }

    private func cell(_ c: TomoCharacter, count: String?, needs: String?) -> some View {
        let shown = revealed.contains(c.rawValue)
        return Button {
            var now = revealed
            if shown { now.remove(c.rawValue) } else { now.insert(c.rawValue) }
            withAnimation { save(now) }
        } label: {
            VStack(spacing: 6) {
                picture(c, shown: shown)
                Text(verbatim: c.label)
                    .font(.footnote.weight(.semibold))
                    .multilineTextAlignment(.center)
                    .foregroundStyle(Color.primary)
                if let count { badge(count) }
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        // Plain: several buttons share this row, and each takes its own taps.
        .buttonStyle(.plain)
        .accessibilityLabel(Text(verbatim: [c.label, needs.map { "\($0): \(count ?? "")" }].compactMap { $0 }.joined(separator: ", ")))
        .accessibilityValue(shown ? Text(verbatim: "") : Text("Hidden character"))
    }

    /// Its happy drawing, or the same drawing as one flat shape. Zoomed so
    /// the drawing itself (not its empty square) fills the spot.
    private func picture(_ c: TomoCharacter, shown: Bool) -> some View {
        let side: CGFloat = 64
        let name = TomoArt.imageName(c, .happy, 1)
        let box = name.flatMap { TomoArt.inkBounds($0) } ?? CGRect(x: 0.2, y: 0.2, width: 0.6, height: 0.6)
        let zoomed = side / max(box.width, box.height, 0.1)
        return Group {
            if let name {
                Image(name)
                    .renderingMode(shown ? .original : .template)
                    .resizable()
                    .scaledToFit()
                    .foregroundStyle(Color.secondary)
            }
        }
        .frame(width: zoomed, height: zoomed)
        .offset(x: zoomed * (0.5 - box.midX), y: zoomed * (0.5 - box.midY))
        .frame(width: side, height: side)
    }

    private func badge(_ text: String) -> some View {
        Text(verbatim: text)
            .font(.caption.weight(.bold).monospacedDigit())
            .padding(.horizontal, 9)
            .frame(minHeight: badgeHeight)
            .background(Color.accentColor.opacity(0.18), in: Capsule())
    }

    private func save(_ characters: Set<String>) {
        revealedRaw = characters.sorted().joined(separator: ",")
    }
}
