import Foundation

/// While a pet is open its save is refreshed once a minute, so a crash or
/// iOS closing the app costs a minute at most (before Dec 2026 it was only
/// written on leaving the page). One per run of an engine's live loop.
///
/// The emulator thread only copies what to write, between two frames; the
/// files themselves are written on a queue, so play never waits for the
/// disk. Not for phone games (Tamagotchi Monster), whose save closes the
/// game. Android: host.c autosave.
final class AutoSave {
    /// Copies the save and returns what writes it; nil if there is nothing
    /// to save. Runs on the emulator thread.
    typealias Collect = () -> (() -> Void)?

    private static let interval: UInt64 = 60_000_000_000
    /// Shared by every pet and serial, so saves land in the order they were made.
    private static let queue = DispatchQueue(label: "TamaEmu.AutoSave", qos: .utility)

    private var due = DispatchTime.now().uptimeNanoseconds + interval

    /// Call once per frame, from the emulator thread. Waits while two pets
    /// are connected: a snapshot of half a visit is no use to either.
    func tick(linked: Bool, collect: Collect) {
        let now = DispatchTime.now().uptimeNanoseconds
        guard now >= due, !linked else { return }
        due = now + Self.interval
        guard let write = collect() else { return }
        Self.queue.async(execute: write)
    }

    /// The same for the engines whose save is a few plain files. `files` is
    /// written in order; `caughtUpTo` is the moment that state is lived up to.
    func tick(linked: Bool, paths: SavePaths, contents: () -> (files: [(data: Data?, url: URL)], caughtUpTo: Date)) {
        tick(linked: linked) {
            let (files, caughtUpTo) = contents()
            // Without a state there is nothing to resume from later.
            guard let first = files.first, first.data != nil else { return nil }
            return {
                try? paths.ensureDirectoriesExist()
                var written = true
                for file in files {
                    guard let data = file.data else { continue }
                    if (try? data.write(to: file.url, options: .atomic)) == nil { written = false }
                }
                if written { paths.lastSavedAt = caughtUpTo }
            }
        }
    }

    /// Waits for saves still being written. Call after stopping an engine
    /// and before writing, replacing or deleting its files.
    static func finish() {
        queue.sync {}
    }
}
