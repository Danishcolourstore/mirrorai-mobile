import SwiftUI

private enum Ink {
    static let noir = Color(red: 0.055, green: 0.051, blue: 0.043)
    static let ivory = Color(red: 0.953, green: 0.933, blue: 0.894)
    static let muted = Color(red: 0.612, green: 0.584, blue: 0.541)
    static let gold = Color(red: 0.722, green: 0.592, blue: 0.353)
    static func title(_ s: CGFloat = 40) -> Font { .custom("CormorantGaramond-LightItalic", size: s) }
    static let label = Font.system(size: 11, weight: .medium)
}

struct RootView: View {
    @EnvironmentObject var model: AppModel
    var body: some View {
        ZStack {
            Ink.noir.ignoresSafeArea()
            if !model.signedIn { SignInView() }
            else if model.weddingId.isEmpty { WeddingsView() }
            else { ImportView(importer: model.importer) }
        }
        .foregroundStyle(Ink.ivory)
    }
}

struct SignInView: View {
    @EnvironmentObject var model: AppModel
    @State private var email = ""
    @State private var password = ""
    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            Text("MIRRORAI").font(Ink.label).kerning(1.6).foregroundStyle(Ink.gold)
            Text("Every frame,\nthe moment\nit’s made.").font(Ink.title())
            TextField("Email", text: $email).textContentType(.username).keyboardType(.emailAddress).textInputAutocapitalization(.never)
            SecureField("Password", text: $password).textContentType(.password)
            TextField("MirrorAI server address", text: $model.supabaseURL).textInputAutocapitalization(.never)
            TextField("Public app key", text: $model.anonKey).textInputAutocapitalization(.never)
            if let n = model.notice { Text(n).font(.footnote).foregroundStyle(Ink.muted) }
            Button { Task { await model.signIn(email: email, password: password) } } label: {
                Text("SIGN IN").font(Ink.label).kerning(1.6).frame(maxWidth: .infinity, minHeight: 54)
                    .background(Ink.ivory).foregroundStyle(Ink.noir)
            }
        }
        .padding(24)
    }
}

struct WeddingsView: View {
    @EnvironmentObject var model: AppModel
    var body: some View {
        List(model.weddings) { w in
            Button {
                model.weddingId = w.id; model.weddingName = w.couple_names ?? "Wedding"
                model.importer.start()
            } label: {
                VStack(alignment: .leading) {
                    Text(w.couple_names ?? "Untitled wedding").font(Ink.title(24))
                    if let d = w.date_start { Text(d).font(.footnote).foregroundStyle(Ink.muted) }
                }
            }
            .listRowBackground(Ink.noir)
        }
        .scrollContentBackground(.hidden)
    }
}

struct ImportView: View {
    @EnvironmentObject var model: AppModel
    @ObservedObject var importer: CameraImporter
    @State private var selected = Set<String>()
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("LIVE WEDDING").font(Ink.label).kerning(1.6).foregroundStyle(Ink.gold)
            Text(model.weddingName).font(Ink.title())
            Text(importer.statusLine).font(.footnote).foregroundStyle(Ink.muted)
            Toggle("Review before guests see", isOn: $model.reviewFirst).tint(Ink.gold)
            ScrollView {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 2), count: 3), spacing: 2) {
                    ForEach(model.frames) { f in
                        ZStack(alignment: .bottomLeading) {
                            if let img = UIImage(contentsOfFile: f.localPath)?.preparingThumbnail(of: CGSize(width: 360, height: 360)) {
                                Image(uiImage: img).resizable().scaledToFill()
                            } else { Ink.noir }
                            Text(label(f.state)).font(.system(size: 9, weight: .medium)).padding(4).background(Ink.noir)
                        }
                        .frame(height: 120).clipped()
                        .overlay(Rectangle().stroke(selected.contains(f.id) ? Ink.gold : .clear, lineWidth: 2))
                        .onTapGesture { if selected.contains(f.id) { selected.remove(f.id) } else { selected.insert(f.id) } }
                    }
                }
            }
            if !selected.isEmpty {
                HStack {
                    Button("Approve \(selected.count)") { model.set(selected, to: .waiting); selected = [] }
                    Spacer()
                    Button("Hold") { model.set(selected, to: .review); selected = [] }
                    Spacer()
                    Button("Remove") { model.set(selected, to: .removed); selected = [] }
                }
                .font(Ink.label)
            }
        }
        .padding(24)
    }

    private func label(_ s: Frame.State) -> String {
        switch s {
        case .review: "REVIEW"; case .waiting: "WAITING"; case .sending: "SENDING"
        case .inGallery: "IN GALLERY"; case .removed: "REMOVED"; case .needsYou: "NEEDS YOU"
        }
    }
}
