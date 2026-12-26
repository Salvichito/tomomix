import SwiftUI

/// The album (book icon): every tomomix that's left, newest first. A
/// grown-up one goes when the player catches it a new star (it hops off
/// happily); any other leaves at its ending (§12). A grown-up of a kind the
/// player never had is shown from the moment it grows up. Kept in its own file
/// next to the save, so a new star, a restore or an import never touch it.
enum TomomixAlbum {
    struct Entry: Codable, Identifiable, Equatable {
        enum Farewell: String, Codable {
            /// Went off happily when the player caught a new star.
            case newStar
            /// Its life ended (§12).
            case ending
        }
        /// Its star's landing time: one per tomomix, so it's never added twice.
        var id: Date
        var character: TomoCharacter
        var name: String
        var from: Date
        var to: Date
        var ageYears: Int
        var farewell: Farewell
    }

    static var url: URL {
        TomomixStore.saveURL.deletingLastPathComponent().appendingPathComponent("album.json")
    }

    static func load() -> [Entry] {
        guard let data = try? Data(contentsOf: url),
              let entries = try? JSONDecoder().decode([Entry].self, from: data) else { return [] }
        // Repairs an album that has the same tomomix twice (see key): kept once, written back.
        let unique = deduped(entries)
        if unique.count != entries.count { write(unique) }
        return unique
    }

    /// Whether two entries' times (their star's landing) are the same tomomix: within a
    /// second. A copy that went through an Android device comes back a fraction of a second
    /// off (whole milliseconds there), which once showed every grown-up twice after syncing.
    static func same(_ a: Date, _ b: Date) -> Bool { abs(a.timeIntervalSince(b)) < 1 }

    /// Each tomomix once, first one kept.
    static func deduped(_ entries: [Entry]) -> [Entry] {
        var kept: [Entry] = []
        for entry in entries where !kept.contains(where: { same($0.id, entry.id) }) { kept.append(entry) }
        return kept
    }

    /// Sync put another device's copy of this tomomix in place: the album becomes the one that
    /// came with it (the one here is in the backup made just before). Merging brought in that
    /// device's other tomomixis, ones that never lived here.
    static func replace(with incoming: [Entry], alive: TomoBrain?) {
        var entries = deduped(incoming)
        if let alive, alive.phase != .departed { entries.removeAll { same($0.id, alive.birthTime) } }
        write(entries.sorted { $0.to > $1.to })
    }

    /// The player took this one out of the album.
    static func remove(_ entry: Entry) {
        write(load().filter { !same($0.id, entry.id) })
    }

    /// Adds this tomomix (once). Only one that was really born: a star
    /// still pulsing has no one to remember.
    static func add(_ brain: TomoBrain, name: String?, farewell: Entry.Farewell, at date: Date) {
        guard brain.phase != .star else { return }
        var entries = load()
        guard !entries.contains(where: { same($0.id, brain.birthTime) }) else { return }
        entries.insert(Entry(id: brain.birthTime, character: brain.character, name: name ?? "",
                             from: brain.birthTime, to: brain.departedAt ?? date,
                             ageYears: brain.ageYears, farewell: farewell), at: 0)
        write(entries)
    }

    private static func write(_ entries: [Entry]) {
        if let data = try? JSONEncoder().encode(entries) {
            try? data.write(to: url, options: .atomic)
        }
    }

    /// Adds entries from a backup or an exported file to the album, never
    /// dropping any it already has (the album only ever grows), and
    /// without the tomomix that's alive now: after a restore or import it
    /// may be one that had left, and it'll go back in when it leaves again.
    static func merge(_ incoming: [Entry], alive: TomoBrain?) {
        var entries = deduped(load() + incoming)
        if let alive, alive.phase != .departed { entries.removeAll { same($0.id, alive.birthTime) } }
        write(entries.sorted { $0.to > $1.to })
    }

    // MARK: Forms still to collect (silhouettes)

    private static let seenKey = "tomomixSeenForms"

    /// Remembers a child or teen form once the player has seen it: it
    /// counts as collected without having to leave at that stage.
    static func markSeen(_ character: TomoCharacter) {
        guard character.stage == .child || character.stage == .teen else { return }
        var seen = UserDefaults.standard.stringArray(forKey: seenKey) ?? []
        guard !seen.contains(character.rawValue) else { return }
        seen.append(character.rawValue)
        UserDefaults.standard.set(seen, forKey: seenKey)
    }

    /// The tomomix that's alive, as an entry, when it's a grown-up of a kind the album doesn't
    /// have yet: shown first right away, instead of its silhouette. Never saved; the real entry
    /// is added when it leaves.
    static func newGrownUp(_ brain: TomoBrain, name: String?, in entries: [Entry], at date: Date) -> Entry? {
        guard brain.phase == .alive, brain.character.stage == .adult,
              !entries.contains(where: { $0.character == brain.character }) else { return nil }
        return Entry(id: brain.birthTime, character: brain.character, name: name ?? "",
                     from: brain.birthTime, to: date, ageYears: brain.ageYears, farewell: .newStar)
    }

    /// Forms not collected yet, shown as silhouettes after the album's
    /// tomomixis: a grown-up until there's one of that kind in `entries`
    /// (left, or alive: newGrownUp), a child or teen until the player has seen it. Not the baby.
    static func missing(_ entries: [Entry]) -> [TomoCharacter] {
        let seen = Set(UserDefaults.standard.stringArray(forKey: seenKey) ?? [])
        let kept = Set(entries.map(\.character))
        return TomoCharacter.allCases.filter { c in
            switch c.stage {
            case .baby: false
            case .adult: !kept.contains(c)
            case .child, .teen: !kept.contains(c) && !seen.contains(c.rawValue)
            }
        }
    }
}

/// The album on top of the game screen: four tomomixis a page (2 × 2),
/// each with its picture, name, age and the dates it was with you. Swipe,
/// or A / B, to turn the page; C or the book icon closes it.
struct TomoAlbumView: View {
    let entries: [TomomixAlbum.Entry]
    /// Forms still to collect, shown as silhouettes after the entries.
    var missing: [TomoCharacter] = []
    /// The first entry is the tomomix that's alive (TomomixAlbum.newGrownUp).
    var firstIsAlive = false
    let page: Int
    let onPage: (Int) -> Void
    /// Long-press "Remove from Album…" (asks first).
    var onRemove: ((TomomixAlbum.Entry) -> Void)?
    @State private var removing: TomomixAlbum.Entry?

    static let perPage = 4
    static func pages(_ count: Int) -> Int { max(1, (count + perPage - 1) / perPage) }

    private static let ink = TomoColors.panelInk

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width, h = geo.size.height
            let total = entries.count + missing.count
            let pages = Self.pages(total)
            VStack(spacing: 0) {
                if total == 0 {
                    Spacer()
                    Text("No one here yet")
                        .font(.tomo(.headline))
                    Text("Every tomomix that leaves is kept here.")
                        .font(.tomo(.footnote))
                        .multilineTextAlignment(.center)
                        .opacity(0.6)
                        .padding(.horizontal, 16)
                        .padding(.top, 6)
                    Spacer()
                } else {
                    let shown = Array((page * Self.perPage)..<min(total, (page + 1) * Self.perPage))
                    // Two rows filling the card (less room for the page dots).
                    let cellH = (h - (pages > 1 ? 30 : 12)) / 2
                    LazyVGrid(columns: [GridItem(.flexible(), spacing: 0), GridItem(.flexible(), spacing: 0)], spacing: 0) {
                        ForEach(shown, id: \.self) { i in
                            if i < entries.count {
                                let alive = firstIsAlive && i == 0
                                cell(entries[i], alive: alive, width: w / 2, height: cellH)
                                    .contextMenu {
                                        if onRemove != nil, !alive {
                                            Button("Remove from Album…", systemImage: "trash", role: .destructive) { removing = entries[i] }
                                        }
                                    }
                            } else {
                                silhouette(missing[i - entries.count], width: w / 2, height: cellH)
                            }
                        }
                    }
                    .padding(.top, 6)
                    Spacer(minLength: 0)
                    if pages > 1 {
                        HStack(spacing: 6) {
                            ForEach(0..<pages, id: \.self) { i in
                                Circle().fill(Self.ink.opacity(i == page ? 0.8 : 0.2)).frame(width: 6, height: 6)
                            }
                        }
                        .frame(height: 18)
                    }
                }
            }
            .foregroundStyle(Self.ink)
            .frame(width: w, height: h)
            .confirmationDialog(removing.map { "Remove \($0.name.isEmpty ? "Tomomix" : $0.name) from the album?" } ?? "",
                                isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                                titleVisibility: .visible, presenting: removing) { entry in
                Button("Remove from Album", role: .destructive) { onRemove?(entry); removing = nil }
            } message: { _ in
                Text("This can't be undone.")
            }
            .contentShape(Rectangle())
            // Like a book: tap the right half for the next page, the left
            // half for the one before.
            .onTapGesture(coordinateSpace: .local) { p in
                let next = page + (p.x < w / 2 ? -1 : 1)
                if next >= 0, next < pages { onPage(next) }
            }
            // Or swipe. Ahead of the gallery's own page swipe, so turning
            // the album's pages doesn't change Tamas instead.
            .highPriorityGesture(DragGesture(minimumDistance: 20).onEnded { g in
                guard abs(g.translation.width) > abs(g.translation.height) else { return }
                let next = page + (g.translation.width < 0 ? 1 : -1)
                if next >= 0, next < pages { onPage(next) }
            })
        }
    }

    /// One tomomix: its picture on the left; name, age and dates beside it.
    /// One that's still alive has no badge and no last day yet.
    private func cell(_ e: TomomixAlbum.Entry, alive: Bool, width: CGFloat, height: CGFloat) -> some View {
        let picture = min(height * 0.8, width * 0.44)
        // Zoomed so the drawing itself (not its empty square) fills the spot.
        let box = TomoArt.imageName(e.character, .idle, 1).flatMap { TomoArt.inkBounds($0) }
            ?? CGRect(x: 0.2, y: 0.2, width: 0.6, height: 0.6)
        let zoomed = picture / max(box.width, box.height, 0.1)
        return HStack(spacing: 8) {
            TomoSprite(character: e.character, pose: .idle)
                .frame(width: zoomed, height: zoomed)
                .offset(x: zoomed * (0.5 - box.midX), y: zoomed * (0.5 - box.midY))
                .frame(width: picture, height: picture)
                .overlay(alignment: .topTrailing) {
                    // How it left: its star (off happily), or a little moon (its ending).
                    Group {
                        if alive {
                            EmptyView()
                        } else if e.farewell == .newStar, let star = TomoArt.item("tomo-star-fallen") {
                            Image(star).resizable().scaledToFit()
                        } else {
                            Image(systemName: "moon.fill").resizable().scaledToFit()
                                .foregroundStyle(Self.ink.opacity(0.35))
                        }
                    }
                    .frame(width: picture * 0.24, height: picture * 0.24)
                    .offset(x: picture * 0.06, y: -picture * 0.04)
                }
            VStack(alignment: .leading, spacing: 2) {
                Text(e.name.isEmpty ? "Tomomix" : e.name)
                    .font(.system(size: 16, weight: .heavy, design: .rounded))
                    .lineLimit(1).minimumScaleFactor(0.5)
                Text("Age \(e.ageYears)")
                    .font(.system(size: 13, weight: .bold, design: .rounded))
                    .opacity(0.7)
                Text(alive ? Self.since(e.from) : Self.dates(e.from, e.to))
                    .font(.system(size: 12, weight: .semibold, design: .rounded))
                    .lineLimit(2).minimumScaleFactor(0.6)
                    .opacity(0.55)
            }
            Spacer(minLength: 0)
        }
        .padding(.leading, 10)
        .frame(width: width, height: height)
    }

    /// A form not collected yet: its drawing as a dark shape, no name.
    private func silhouette(_ c: TomoCharacter, width: CGFloat, height: CGFloat) -> some View {
        let picture = min(height * 0.8, width * 0.44)
        let box = TomoArt.imageName(c, .idle, 1).flatMap { TomoArt.inkBounds($0) }
            ?? CGRect(x: 0.2, y: 0.2, width: 0.6, height: 0.6)
        let zoomed = picture / max(box.width, box.height, 0.1)
        return HStack(spacing: 8) {
            TomoSprite(character: c, pose: .idle)
                .colorMultiply(.black)
                .opacity(0.18)
                .frame(width: zoomed, height: zoomed)
                .offset(x: zoomed * (0.5 - box.midX), y: zoomed * (0.5 - box.midY))
                .frame(width: picture, height: picture)
            Text(verbatim: "???")
                .font(.system(size: 16, weight: .heavy, design: .rounded))
                .opacity(0.3)
            Spacer(minLength: 0)
        }
        .padding(.leading, 10)
        .frame(width: width, height: height)
    }

    /// "Mar 3 –", for one that's still here.
    static func since(_ from: Date) -> String {
        let day = dates(from, from)
        return "\(day) –"
    }

    /// "Mar 3 –" / "Mar 21" on two lines, with the years only when it
    /// wasn't this year.
    static func dates(_ from: Date, _ to: Date) -> String {
        let cal = Calendar.current
        let thisYear = cal.component(.year, from: Date())
        let sameYear = cal.component(.year, from: from) == thisYear && cal.component(.year, from: to) == thisYear
        let style = sameYear ? Date.FormatStyle().month(.abbreviated).day()
                             : Date.FormatStyle().month(.abbreviated).day().year(.twoDigits)
        let a = from.formatted(style), b = to.formatted(style)
        return a == b ? a : "\(a) –\n\(b)"
    }
}
