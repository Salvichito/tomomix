import CV3Emu
import SwiftUI
import TamaCore

/// Settings → Passwords (Connection V3): what the toy's Password menu gives,
/// each with the password for its own user name. Tamagotchi Town made these
/// until it closed; how they work is in ios_v3_compat.c. Tapping one has the
/// toy type it, over its own buttons.
struct PasswordsView: View {
    let device: TamaDevice
    let viewModel: V3PlayViewModel
    /// After a choice: back to the toy, to watch it type.
    var onChosen: () -> Void

    @State private var eeprom: [UInt8] = []

    private var connected: Bool { viewModel.linkPeerName != nil }

    var body: some View {
        List {
            Section {
                Text("Tap one and \(device.title) goes to its Password menu and types it. Press any button to stop it.")
                Text(connected ? "Disconnect to use a password." : "The menu won't open for an egg, or while your pet is asleep or sick.")
                    .foregroundStyle(.secondary)
            }
            if eeprom.isEmpty {
                Text("Catching up…").foregroundStyle(.secondary)
            } else {
                Section {
                    ForEach(V3Passwords.souvenirs) { item in
                        row(item, code: V3Passwords.code(for: item.id, eeprom: eeprom), collected: V3Passwords.has(item.id, eeprom: eeprom))
                    }
                } header: {
                    HStack {
                        Text("Souvenirs")
                        Spacer()
                        Text("\(V3Passwords.souvenirs.filter { V3Passwords.has($0.id, eeprom: eeprom) }.count) of \(V3Passwords.souvenirs.count)")
                    }
                } footer: {
                    Text("Free. Tamagotchi Town used to give these. They only work with the user name \(V3Passwords.userName(eeprom: eeprom)).")
                }
                Section {
                    ForEach(V3Passwords.shopItems) { item in
                        row(item, code: V3Passwords.code(for: item.id, eeprom: eeprom))
                    }
                } header: {
                    Text("Shop Items")
                } footer: {
                    Text("The password offers you the item, and you buy it with Gotchi Points. Press B on the toy to pay.")
                }
                Section {
                    ForEach(V3Passwords.secrets) { secret in
                        row(secret.item, code: secret.code)
                    }
                } header: {
                    Text("Secret Passwords")
                } footer: {
                    Text("Free, once each, with any user name.")
                }
            }
        }
        .navigationTitle("Passwords")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            // The toy runs on behind Settings: its name and what it has can change.
            while !Task.isCancelled {
                let now = viewModel.eepromNow().map { [UInt8]($0) } ?? []
                if now != eeprom { eeprom = now }
                try? await Task.sleep(for: .seconds(1))
            }
        }
    }

    private func row(_ item: V3Passwords.Item, code: String, collected: Bool = false) -> some View {
        Button {
            viewModel.typePassword(code)
            onChosen()
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.name).foregroundStyle(Color.primary)
                    Text(verbatim: "\(code.prefix(5)) \(code.suffix(5))")
                        .font(.footnote.monospacedDigit())
                        .foregroundStyle(.secondary)
                }
                Spacer()
                if collected {
                    Image(systemName: "checkmark").accessibilityLabel("Collected")
                } else if item.price > 0 {
                    Text(verbatim: "\(item.price) P").foregroundStyle(.secondary)
                }
            }
        }
        .disabled(connected)
    }
}

enum V3Passwords {
    struct Item: Identifiable {
        let id: Int
        let price: Int
        let name: String
        init(_ id: Int, _ price: Int, _ name: String) { self.id = id; self.price = price; self.name = name }
    }

    /// The ten digits, the toy's top row first.
    static func code(for item: Int, eeprom: [UInt8]) -> String {
        guard eeprom.count >= Int(IOS_V3_EEPROM_SIZE) else { return "" }
        var out = [CChar](repeating: 0, count: 11)
        guard ios_v3_password(eeprom, Int32(item), &out) else { return "" }
        return String(decoding: out.prefix(10).map { UInt8(bitPattern: $0) }, as: UTF8.self)
    }

    static func has(_ souvenir: Int, eeprom: [UInt8]) -> Bool {
        let bit = souvenir - 0x80
        return eeprom.count > 0x343 && eeprom[0x340 + bit / 8] >> (bit % 8) & 1 == 1
    }

    /// The owner's name as the toy keeps it (letter codes in ios_v3.h).
    static func userName(eeprom: [UInt8]) -> String {
        guard eeprom.count > 0x3F4 else { return "—" }
        let letters = Array("ABCDEFGHIJ!?KLMNOPQRSTUVWXYZ")
        let name = String(eeprom[0x3F0...0x3F4].map { (0x51...0x6C).contains($0) ? letters[Int($0) - 0x51] : " " })
            .trimmingCharacters(in: .whitespaces)
        return name.isEmpty ? "—" : name
    }

    /// Two passwords written into the game itself, the same for everyone.
    struct Secret: Identifiable {
        let item: Item
        let code: String
        var id: Int { item.id }
    }
    static let secrets: [Secret] = [
        Secret(item: Item(0x05, 0, String(localized: "Pen")), code: "6353286367"),
        Secret(item: Item(0x6A, 0, String(localized: "Mystery Item")), code: "3247991490"),
    ]

    static let souvenirs: [Item] = [
        Item(0x80, 0, String(localized: "Passport")),
        Item(0x81, 0, String(localized: "Silver Key")),
        Item(0x82, 0, String(localized: "Gold Key")),
        Item(0x83, 0, String(localized: "Map")),
        Item(0x84, 0, String(localized: "Textbook")),
        Item(0x85, 0, String(localized: "Computer")),
        Item(0x86, 0, String(localized: "Medal")),
        Item(0x87, 0, String(localized: "Cell Phone")),
        Item(0x88, 0, String(localized: "Bicycle")),
        Item(0x89, 0, String(localized: "Skis")),
        Item(0x8A, 0, String(localized: "Palm Tree")),
        Item(0x8B, 0, String(localized: "Surfboard")),
        Item(0x8C, 0, String(localized: "Panda")),
        Item(0x8D, 0, String(localized: "Maracas")),
        Item(0x8E, 0, String(localized: "Ring")),
        Item(0x8F, 0, String(localized: "Cape")),
        Item(0x90, 0, String(localized: "Crown")),
        Item(0x91, 0, String(localized: "Skateboard")),
        Item(0x92, 0, String(localized: "Balloons")),
        Item(0x93, 0, String(localized: "Baseball Cap")),
        Item(0x94, 0, String(localized: "Teddy Bear")),
        Item(0x95, 0, String(localized: "Golden Tamagotchi")),
        Item(0x96, 0, String(localized: "Rare CD")),
        Item(0x97, 0, String(localized: "Rare Shoes")),
        Item(0x98, 0, String(localized: "Poster 1")),
        Item(0x99, 0, String(localized: "Poster 2")),
        Item(0x9A, 0, String(localized: "Poster 3")),
        Item(0x9B, 0, String(localized: "Bandai Badge")),
        Item(0x9C, 0, String(localized: "Microphone")),
        Item(0x9D, 0, String(localized: "Suitcase")),
        Item(0x9E, 0, String(localized: "Trophy")),
        Item(0x9F, 0, String(localized: "Painting")),
    ]

    /// Names and prices as the game shows them; food has no name there.
    static let shopItems: [Item] = [
        Item(0x00, 200, String(localized: "Ball")),
        Item(0x01, 110, String(localized: "Pencil")),
        Item(0x02, 1000, String(localized: "Wig")),
        Item(0x03, 800, String(localized: "Sunglasses")),
        Item(0x04, 1000, String(localized: "RC Car")),
        Item(0x06, 600, String(localized: "Weights")),
        Item(0x07, 1500, String(localized: "RC Toy")),
        Item(0x09, 500, String(localized: "Bow")),
        Item(0x0A, 100, String(localized: "Darts")),
        Item(0x0B, 800, String(localized: "Building Blocks")),
        Item(0x0C, 700, String(localized: "Cap")),
        Item(0x0D, 700, String(localized: "Bow Tie")),
        Item(0x0E, 1000, String(localized: "Wings")),
        Item(0x22, 3000, String(localized: "Mirror")),
        Item(0x23, 80, String(localized: "Make-up")),
        Item(0x24, 1400, String(localized: "Boom Box")),
        Item(0x2B, 500, String(localized: "Music Disc")),
        Item(0x2D, 1000, String(localized: "Shirt")),
        Item(0x31, 1900, String(localized: "Shoes")),
        Item(0x40, 1400, String(localized: "Doll")),
        Item(0x41, 500, String(localized: "Umbrella")),
        Item(0x43, 1800, String(localized: "Roller Skates")),
        Item(0x44, 1400, String(localized: "Action Figure")),
        Item(0x47, 1800, String(localized: "Trumpet")),
        Item(0x48, 1600, String(localized: "Drum")),
        Item(0x49, 5500, String(localized: "Throne")),
        Item(0x4A, 1500, String(localized: "Music Player")),
        Item(0x4D, 5000, String(localized: "TV")),
        Item(0x15, 200, String(localized: "Omelet")),
        Item(0x1D, 180, String(localized: "Hamburger")),
        Item(0x58, 150, String(localized: "Hot Dog")),
        Item(0x56, 150, String(localized: "Taco")),
        Item(0x29, 160, String(localized: "Sandwich")),
        Item(0x5D, 200, String(localized: "Spaghetti")),
        Item(0x27, 200, String(localized: "Drumstick")),
        Item(0x21, 180, String(localized: "Kebab")),
        Item(0x57, 110, String(localized: "Corn Dog")),
        Item(0x2F, 180, String(localized: "Rice Bowl")),
        Item(0x68, 100, String(localized: "Stew")),
        Item(0x67, 600, String(localized: "Roast Turkey")),
        Item(0x2C, 90, String(localized: "Fish")),
        Item(0x5F, 80, String(localized: "Corn")),
        Item(0x33, 100, String(localized: "Cheese")),
        Item(0x37, 140, String(localized: "Pie")),
        Item(0x17, 80, String(localized: "Milk")),
        Item(0x1E, 80, String(localized: "French Fries")),
        Item(0x5A, 90, String(localized: "Popcorn")),
        Item(0x3B, 110, String(localized: "Donut")),
        Item(0x20, 120, String(localized: "Roll Cake")),
        Item(0x25, 120, String(localized: "Cupcake")),
        Item(0x2A, 150, String(localized: "Cake")),
        Item(0x2E, 150, String(localized: "Chocolate Cake")),
        Item(0x65, 150, String(localized: "Cookie")),
        Item(0x64, 150, String(localized: "Chocolate Heart")),
        Item(0x28, 120, String(localized: "Ice Cream")),
        Item(0x16, 130, String(localized: "Sundae")),
        Item(0x38, 100, String(localized: "Ice Pop")),
        Item(0x26, 80, String(localized: "Fruit Punch")),
        Item(0x4F, 120, String(localized: "Soda")),
        Item(0x34, 130, String(localized: "Energy Drink")),
        Item(0x1A, 130, String(localized: "Bananas")),
        Item(0x1B, 90, String(localized: "Cherries")),
        Item(0x63, 160, String(localized: "Grapes")),
        Item(0x5C, 140, String(localized: "Pineapple")),
        Item(0x5B, 70, String(localized: "Pear")),
        Item(0x60, 500, String(localized: "Melon")),
    ]
}
