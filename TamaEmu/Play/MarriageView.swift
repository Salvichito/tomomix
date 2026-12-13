import CT18Emu
import SwiftUI
import UniformTypeIdentifiers

/// Marry a Meets/On Tama to a partner put together from MyMeets character
/// parts, the way MyMeets (Bolter's Windows program) does it: pick a body,
/// face, head and back from the player's own MyMeets files, colour them,
/// choose how the genes work, then the Tama visits the "app" and comes home
/// married. The steps themselves run in the core (ios_t18_marry.c); the page
/// shows what to press on the Tama (MarriageBanner).
struct MarriageView: View {
    let viewModel: T18PlayViewModel
    @Environment(\.dismiss) private var dismiss

    @State private var installed = MyMeetsParts.shared.isInstalled
    @State private var loaded = false
    @State private var importing = false
    @State private var importError: String?
    @State private var part: MyMeetsParts.Part = .body
    @State private var ids: [Int] = [16, 16, 16, 16]
    @State private var palettes: [Int] = [0, 0, 0, 0]
    @State private var genes = 0
    @State private var babySex = 0
    @State private var english = true
    @State private var isAdult: Bool?
    @State private var confirmRemove = false

    private var parts: MyMeetsParts { .shared }

    var body: some View {
        NavigationStack {
            Group {
                if installed && loaded {
                    designer
                } else if installed {
                    ProgressView("Loading parts…")
                } else {
                    importPrompt
                }
            }
            .navigationTitle("Marriage")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                if installed && loaded {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Marry") { marry() }
                            .disabled(!viewModel.canMarry || isAdult != true)
                    }
                }
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.folder, .zip]) { result in
            guard case .success(let url) = result else { return }
            do {
                try parts.importParts(from: url)
                installed = true
                load()
            } catch {
                importError = error.localizedDescription
            }
        }
        .alert("Couldn't Add the Parts", isPresented: Binding(get: { importError != nil }, set: { if !$0 { importError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(importError ?? "")
        }
        .confirmationDialog("Remove the MyMeets parts?", isPresented: $confirmRemove, titleVisibility: .visible) {
            Button("Remove", role: .destructive) {
                parts.removeParts()
                installed = false
                loaded = false
            }
        } message: {
            Text("They're deleted from this app. You can add them again from your MyMeets folder.")
        }
        .task {
            english = viewModel.selectedDevice.modelID.hasPrefix("on-")
            isAdult = viewModel.tamaIsAdult
            if installed { load() }
        }
    }

    // MARK: - Import

    private var importPrompt: some View {
        VStack(spacing: 16) {
            Image(systemName: "heart.circle")
                .font(.system(size: 56))
                .foregroundStyle(.pink)
            Text("Marry your \(viewModel.selectedDevice.title) to a partner you design")
                .font(.headline)
                .multilineTextAlignment(.center)
            Text("This uses the character parts from MyMeets. Choose your MyMeets folder (or its .zip). Only the character files are copied into the app.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button {
                importing = true
            } label: {
                Label("Choose MyMeets Folder…", systemImage: "folder")
            }
            .buttonStyle(.borderedProminent)
        }
        .padding(32)
    }

    private func load() {
        loaded = parts.load()
        if loaded, !ids.enumerated().allSatisfy({ parts.usable($0.element, MyMeetsParts.Part(rawValue: $0.offset)!) }) {
            ids = MyMeetsParts.Part.allCases.map { parts.choices(for: $0).first ?? 16 }
        }
    }

    // MARK: - Designer

    private var designer: some View {
        Form {
            Section {
                VStack(spacing: 12) {
                    preview
                    HStack(spacing: 12) {
                        Button {
                            randomize()
                        } label: {
                            Label("Surprise Me", systemImage: "dice")
                        }
                        .buttonStyle(.bordered)
                    }
                }
                .frame(maxWidth: .infinity)
                .listRowBackground(Color.clear)
            }

            Section {
                Picker("Part", selection: $part) {
                    ForEach(MyMeetsParts.Part.allCases) { Text($0.title).tag($0) }
                }
                .pickerStyle(.segmented)
                partGrid
                if parts.colorable(ids[part.rawValue], part) {
                    colorRow
                }
            }

            Section {
                Picker("Genes", selection: $genes) {
                    Text("Like a normal marriage").tag(0)
                    Text("Baby grows into this partner").tag(1)
                    Text("Random").tag(2)
                }
                Picker("Baby", selection: $babySex) {
                    Text("Boy").tag(0)
                    Text("Girl").tag(1)
                }
                Picker("Partner speaks", selection: $english) {
                    Text("English").tag(true)
                    Text("Japanese").tag(false)
                }
            } footer: {
                Text(statusNote)
            }

            Section {
                Button("Bring It Home") {
                    if viewModel.beginMarriage(spec, from: Int32(IOS_T18_MM_FROM_BRING_BACK)) { dismiss() }
                }
                .disabled(!viewModel.canMarry)
                Button("Choose Another MyMeets Folder…") { importing = true }
                Button("Remove MyMeets Parts", role: .destructive) { confirmRemove = true }
            } footer: {
                Text("If your \(viewModel.selectedDevice.title) is still out from an earlier try, bring it home here: then choose GO BACK? → YES on it.")
            }
        }
    }

    private var statusNote: String {
        if !viewModel.canMarry { return String(localized: "\(viewModel.selectedDevice.title) is paused. Resume it to marry.") }
        if isAdult == false { return String(localized: "Your \(viewModel.selectedDevice.title) needs to be grown up to marry.") }
        return String(localized: "Tap Marry, then follow the steps on your \(viewModel.selectedDevice.title)'s page.")
    }

    private var preview: some View {
        let image = parts.partnerImage(ids: ids, palettes: palettes)
        return ZStack {
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .fill(.pink.opacity(0.08))
            if let image {
                Image(decorative: image, scale: 1)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
                    .padding(12)
            }
        }
        .frame(width: 200, height: 200)
        .accessibilityLabel("Partner preview")
    }

    private var partGrid: some View {
        let choices = parts.choices(for: part)
        return ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 56), spacing: 8)], spacing: 8) {
                ForEach(choices, id: \.self) { id in
                    let selected = ids[part.rawValue] == id
                    Button {
                        ids[part.rawValue] = id
                        if !parts.colorable(id, part) { palettes[part.rawValue] = 0 }
                    } label: {
                        Group {
                            if let image = parts.partImage(id, part, palette: selected ? palettes[part.rawValue] : 0) {
                                Image(decorative: image, scale: 1)
                                    .interpolation(.none)
                                    .resizable()
                                    .scaledToFit()
                            } else {
                                Color.clear
                            }
                        }
                        .frame(width: 56, height: 56)
                        .background(RoundedRectangle(cornerRadius: 10).fill(selected ? Color.pink.opacity(0.18) : Color.secondary.opacity(0.08)))
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(selected ? Color.pink : .clear, lineWidth: 2))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(part.title) \(id)")
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
            .padding(.vertical, 4)
        }
        .frame(height: 260)
    }

    private var colorRow: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 10) {
                ForEach(0..<MyMeetsParts.paletteCount, id: \.self) { i in
                    let selected = palettes[part.rawValue] == i
                    Button {
                        palettes[part.rawValue] = i
                    } label: {
                        Circle()
                            .fill(Color(cgColor: MyMeetsParts.swatch(i)))
                            .frame(width: 30, height: 30)
                            .overlay(Circle().stroke(selected ? Color.pink : Color.secondary.opacity(0.4), lineWidth: selected ? 3 : 1))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(i == 0 ? String(localized: "Original colour") : String(localized: "Colour \(i)"))
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
            .padding(.vertical, 4)
        }
    }

    private func randomize() {
        for p in MyMeetsParts.Part.allCases {
            let choices = parts.choices(for: p)
            if let pick = choices.randomElement() { ids[p.rawValue] = pick }
            palettes[p.rawValue] = parts.colorable(ids[p.rawValue], p) ? Int.random(in: 0..<MyMeetsParts.paletteCount) : 0
        }
    }

    private var spec: ios_t18_mm_spec {
        var s = ios_t18_mm_spec()
        s.ids = (Int32(ids[0]), Int32(ids[1]), Int32(ids[2]), Int32(ids[3]))
        s.palette = (Int32(palettes[0]), Int32(palettes[1]), Int32(palettes[2]), Int32(palettes[3]))
        s.baby_sex = UInt8(babySex)
        s.english = english
        s.dna_type = Int32(genes)
        return s
    }

    private func marry() {
        ios_t18_mm_seed(UInt32.random(in: 1...UInt32.max))
        if viewModel.beginMarriage(spec) { dismiss() }
    }
}

/// What to do on the Tama while a marriage is going on, on the Tama's page.
struct MarriageBanner: View {
    let viewModel: T18PlayViewModel
    let status: MarriageStatus

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Label(title, systemImage: icon)
                .font(.subheadline.weight(.semibold))
            if let detail {
                Text(detail)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            if status.step == .marrying {
                ProgressView(value: Double(status.progress), total: 100)
                    .tint(.pink)
            }
            HStack {
                switch status.step {
                case .failed:
                    Button("Try Again") { viewModel.retryMarriage(bringHomeOnly: status.bringingHomeOnly) }
                    if !status.bringingHomeOnly {
                        Button("Just Bring It Home") { viewModel.retryMarriage(bringHomeOnly: true) }
                    }
                    Spacer()
                    Button("Close", role: .cancel) { viewModel.cancelMarriage() }
                case .done:
                    Spacer()
                    Button("OK") { viewModel.dismissMarriage() }
                case .waitVisit, .away, .waitReturn:
                    Spacer()
                    Button("Cancel", role: .cancel) { viewModel.cancelMarriage() }
                default:
                    EmptyView()
                }
            }
            .font(.footnote.weight(.semibold))
            .buttonStyle(.bordered)
        }
        .padding(14)
        .frame(maxWidth: 360, alignment: .leading)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .transition(.opacity.combined(with: .move(edge: .top)))
    }

    private var title: String {
        switch status.step {
        case .waitVisit: String(localized: "On your \(viewModel.selectedDevice.title): CONNECTION → APP → VISIT")
        case .visiting: String(localized: "Your \(viewModel.selectedDevice.title) is visiting…")
        case .away, .waitReturn: String(localized: "Press a button on your \(viewModel.selectedDevice.title), then GO BACK? → YES")
        case .marrying: String(localized: "Getting married…")
        case .bringingBack: String(localized: "Coming home…")
        case .done: status.bringingHomeOnly ? String(localized: "Your \(viewModel.selectedDevice.title) is home") : String(localized: "Married!")
        case .failed: String(localized: "The connection was lost")
        }
    }

    private var detail: String? {
        switch status.step {
        case .waitVisit: String(localized: "Your \(viewModel.selectedDevice.title) needs to be grown up. Keep this page open.")
        case .away, .waitReturn: status.bringingHomeOnly ? String(localized: "It comes home as soon as it connects.") : String(localized: "It comes home married.")
        case .done: status.bringingHomeOnly ? nil : String(localized: "Your \(viewModel.selectedDevice.title) is on its way home with good news.")
        case .failed: String(localized: "Your \(viewModel.selectedDevice.title) may still be out. On it, choose GO BACK? → YES again, then try again.")
        default: nil
        }
    }

    private var icon: String {
        switch status.step {
        case .done: "heart.fill"
        case .failed: "exclamationmark.triangle"
        case .marrying: "heart"
        default: "antenna.radiowaves.left.and.right"
        }
    }
}
