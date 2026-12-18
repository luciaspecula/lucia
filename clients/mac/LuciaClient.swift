import SwiftUI
import AppKit

// [T-remote-client] Внешний клиент Люси под Mac: чат с её телефоном через
// встроенный Tailscale (адрес вида 100.x.y.z:8099 + токен из настроек
// Сеть → Tailscale → Внешний клиент). Протокол — JSON-RPC 2.0.

struct APIError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

struct LuciaAPI {
    let address: String
    let token: String

    func call(_ method: String, params: [String: Any] = [:]) async throws -> [String: Any] {
        guard let url = URL(string: "http://\(address)/") else {
            throw APIError(message: "Неверный адрес: \(address)")
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = 180
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(token, forHTTPHeaderField: "X-Minis-Token")
        let body: [String: Any] = ["jsonrpc": "2.0", "id": 1, "method": method, "params": params]
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (data, resp) = try await URLSession.shared.data(for: req)
        if let http = resp as? HTTPURLResponse, http.statusCode != 200 {
            throw APIError(message: "HTTP \(http.statusCode)")
        }
        let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
        if let err = obj["error"] as? [String: Any] {
            throw APIError(message: (err["message"] as? String) ?? "ошибка RPC")
        }
        return (obj["result"] as? [String: Any]) ?? [:]
    }
}

struct SessionRow: Identifiable {
    let id: String
    let title: String
    let preview: String
    let updatedAt: Double
    let running: Bool

    init?(json: [String: Any]) {
        guard let id = json["id"] as? String else { return nil }
        self.id = id
        let t = (json["title"] as? String) ?? ""
        self.title = t.isEmpty ? "Без названия" : t
        self.preview = (json["lastMessagePreview"] as? String) ?? ""
        self.updatedAt = (json["updatedAt"] as? Double) ?? 0
        self.running = (json["isStreaming"] as? Bool) ?? false
    }
}

struct ChatMessage: Identifiable {
    let id: String
    let role: String
    let text: String
    let toolCount: Int
    let createdAt: Double

    init?(json: [String: Any]) {
        guard let id = json["id"] as? String, let role = json["role"] as? String else { return nil }
        self.id = id
        self.role = role
        self.text = (json["content"] as? String) ?? ""
        self.createdAt = (json["createdAt"] as? Double) ?? 0
        let parts = (json["parts"] as? [[String: Any]]) ?? []
        let tools = (json["toolCalls"] as? [[String: Any]]) ?? []
        let toolParts = parts.filter { (($0["type"] as? String) ?? "").lowercased().contains("tool") }
        self.toolCount = tools.count + toolParts.count
    }
}

@MainActor
final class AppModel: ObservableObject {
    @Published var address: String = UserDefaults.standard.string(forKey: "lucia.address") ?? ""
    @Published var token: String = UserDefaults.standard.string(forKey: "lucia.token") ?? ""
    @Published var configured: Bool = false
    @Published var connected: Bool = false
    @Published var errorText: String?
    @Published var sessions: [SessionRow] = []
    @Published var currentId: String?
    @Published var currentTitle: String = ""
    @Published var messages: [ChatMessage] = []
    @Published var streaming: Bool = false
    @Published var draft: String = ""
    @Published var showSettings: Bool = false
    @Published var busy: Bool = false

    private var pollTask: Task<Void, Never>?
    private var lastTotal: Int = -1

    init() {
        configured = !address.isEmpty && !token.isEmpty
        if configured { startPolling() }
    }

    private var api: LuciaAPI? {
        guard configured else { return nil }
        return LuciaAPI(address: address, token: token)
    }

    func saveConfig() {
        UserDefaults.standard.set(address, forKey: "lucia.address")
        UserDefaults.standard.set(token, forKey: "lucia.token")
        configured = !address.isEmpty && !token.isEmpty
        if configured { startPolling() } else { pollTask?.cancel() }
    }

    func startPolling() {
        pollTask?.cancel()
        pollTask = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                await self.tick()
                let ns: UInt64 = (self.streaming || self.busy) ? 700_000_000 : 1_500_000_000
                try? await Task.sleep(nanoseconds: ns)
            }
        }
    }

    func tick() async {
        guard let api = api else { return }
        do {
            let res = try await api.call("chat.sessions.list", params: ["limit": 50])
            let arr = (res["sessions"] as? [[String: Any]]) ?? []
            sessions = arr.compactMap { SessionRow(json: $0) }
            connected = true
            errorText = nil
            if let id = currentId {
                let st = try await api.call("chat.session.status", params: ["sessionId": id])
                streaming = (st["isStreaming"] as? Bool) ?? false
                if let t = st["title"] as? String, !t.isEmpty { currentTitle = t }
                // chat.messages.list отдаёт С НАЧАЛА (offset=0 — самые старые).
                // Берём хвост: сначала totalCount, потом offset = total - N.
                let limit = 200
                let probe = try await api.call("chat.messages.list", params: ["sessionId": id, "limit": 1])
                let total = (probe["totalCount"] as? NSNumber)?.intValue ?? 0
                let offset = max(0, total - limit)
                let mr = try await api.call(
                    "chat.messages.list",
                    params: ["sessionId": id, "limit": limit, "offset": offset]
                )
                let marr = (mr["messages"] as? [[String: Any]]) ?? []
                messages = marr.compactMap { ChatMessage(json: $0) }
                lastTotal = total
            } else {
                streaming = false
            }
        } catch {
            connected = false
            errorText = error.localizedDescription
        }
    }

    func open(_ id: String) {
        currentId = id
        currentTitle = ""
        messages = []
        streaming = false
        Task { await tick() }
    }

    func newChat() {
        currentId = nil
        currentTitle = ""
        messages = []
        streaming = false
    }

    func send() async {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, let api = api, !busy else { return }
        busy = true
        draft = ""
        do {
            var params: [String: Any] = ["prompt": text, "wait": false]
            if let id = currentId { params["sessionId"] = id }
            let res = try await api.call("chat.prompt", params: params)
            if currentId == nil, let sid = res["sessionId"] as? String {
                currentId = sid
            }
            streaming = true
        } catch {
            errorText = error.localizedDescription
            draft = text
        }
        busy = false
        await tick()
    }

    func cancel() {
        guard let id = currentId, let api = api else { return }
        Task { _ = try? await api.call("chat.session.cancel", params: ["sessionId": id]) }
    }
}

@main
struct LuciaApp: App {
    @StateObject private var model = AppModel()

    var body: some Scene {
        WindowGroup("Люся") {
            RootView()
                .environmentObject(model)
                .frame(minWidth: 920, minHeight: 600)
        }
    }
}

struct RootView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        if model.configured {
            HStack(spacing: 0) {
                SidebarView()
                Divider()
                ChatView()
            }
        } else {
            ConnectView()
        }
    }
}

struct ConnectView: View {
    @EnvironmentObject var model: AppModel
    @State private var addr: String = ""
    @State private var tok: String = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Люся — внешний клиент").font(.title2).bold()
            Text("На телефоне: Настройки → Сеть → Tailscale → «Внешний клиент» — включи и скопируй адрес и токен.")
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            TextField("Адрес (100.x.y.z:8099)", text: $addr)
                .textFieldStyle(.roundedBorder)
            SecureField("Токен", text: $tok)
                .textFieldStyle(.roundedBorder)
            HStack {
                Button("Подключиться") {
                    model.address = addr.trimmingCharacters(in: .whitespacesAndNewlines)
                    model.token = tok.trimmingCharacters(in: .whitespacesAndNewlines)
                    model.saveConfig()
                }
                .buttonStyle(.borderedProminent)
                .disabled(addr.isEmpty || tok.isEmpty)
                Spacer()
            }
            if let err = model.errorText {
                Text(err).foregroundStyle(.red).font(.caption)
            }
        }
        .padding(28)
        .frame(maxWidth: 520)
        .onAppear {
            addr = model.address
            tok = model.token
        }
    }
}

struct SidebarView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Люся").font(.headline)
                Spacer()
                Circle()
                    .fill(model.connected ? Color.green : Color.red)
                    .frame(width: 8, height: 8)
                Button {
                    model.showSettings = true
                } label: {
                    Image(systemName: "gearshape")
                }
                .buttonStyle(.borderless)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)

            Button {
                model.newChat()
            } label: {
                Label("Новый чат", systemImage: "square.and.pencil")
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .buttonStyle(.borderless)
            .padding(.horizontal, 12)
            .padding(.bottom, 8)

            Divider()

            ScrollView {
                LazyVStack(alignment: .leading, spacing: 2) {
                    ForEach(model.sessions) { s in
                        SessionRowView(session: s, selected: s.id == model.currentId)
                            .onTapGesture { model.open(s.id) }
                    }
                }
                .padding(.vertical, 6)
            }
            if let err = model.errorText {
                Text(err)
                    .font(.caption2)
                    .foregroundStyle(.red)
                    .padding(6)
            }
        }
        .frame(width: 240)
        .sheet(isPresented: $model.showSettings) {
            SettingsSheet()
                .environmentObject(model)
                .frame(width: 440, height: 260)
        }
    }
}

struct SessionRowView: View {
    let session: SessionRow
    let selected: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: 4) {
                if session.running {
                    Circle().fill(Color.accentColor).frame(width: 6, height: 6)
                }
                Text(session.title).font(.system(size: 13, weight: selected ? .semibold : .regular)).lineLimit(1)
            }
            if !session.preview.isEmpty {
                Text(session.preview).font(.system(size: 11)).foregroundStyle(.secondary).lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 8)
        .padding(.vertical, 5)
        .background(selected ? Color.accentColor.opacity(0.18) : Color.clear)
        .clipShape(RoundedRectangle(cornerRadius: 6))
        .padding(.horizontal, 6)
        .contentShape(Rectangle())
    }
}

struct SettingsSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var addr: String = ""
    @State private var tok: String = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Подключение").font(.headline)
            TextField("Адрес (100.x.y.z:8099)", text: $addr).textFieldStyle(.roundedBorder)
            SecureField("Токен", text: $tok).textFieldStyle(.roundedBorder)
            HStack {
                Button("Сохранить") {
                    model.address = addr.trimmingCharacters(in: .whitespacesAndNewlines)
                    model.token = tok.trimmingCharacters(in: .whitespacesAndNewlines)
                    model.saveConfig()
                    dismiss()
                }.buttonStyle(.borderedProminent)
                Button("Отмена") { dismiss() }
                Spacer()
                Text(model.connected ? "Связь есть" : "Нет связи")
                    .font(.caption)
                    .foregroundStyle(model.connected ? Color.green : Color.secondary)
            }
        }
        .padding(20)
        .onAppear { addr = model.address; tok = model.token }
    }
}

struct ChatView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text(model.currentTitle.isEmpty ? "Новый чат" : model.currentTitle)
                    .font(.headline)
                    .lineLimit(1)
                Spacer()
                if model.streaming {
                    Button("Остановить") { model.cancel() }
                        .buttonStyle(.borderless)
                        .foregroundStyle(.red)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            Divider()

            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 10) {
                        ForEach(model.messages) { m in
                            MessageRow(message: m).id(m.id)
                        }
                        Color.clear.frame(height: 1).id("bottom")
                    }
                    .padding(16)
                }
                .onChange(of: model.messages.last?.id) { _, _ in
                    withAnimation(.easeOut(duration: 0.15)) { proxy.scrollTo("bottom", anchor: .bottom) }
                }
            }

            Divider()
            HStack(spacing: 8) {
                TextField("Написать Люсе…", text: $model.draft)
                    .textFieldStyle(.roundedBorder)
                    .onSubmit { Task { await model.send() } }
                Button("Отправить") { Task { await model.send() } }
                    .buttonStyle(.borderedProminent)
                    .disabled(model.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || model.busy)
            }
            .padding(10)
        }
    }
}

struct MessageRow: View {
    let message: ChatMessage
    private var isUser: Bool { message.role == "user" }

    var body: some View {
        HStack {
            if isUser { Spacer(minLength: 60) }
            VStack(alignment: isUser ? .trailing : .leading, spacing: 3) {
                if !isUser {
                    Text("Люся").font(.caption).foregroundStyle(.secondary)
                }
                if !message.text.isEmpty {
                    Text(message.text)
                        .textSelection(.enabled)
                        .padding(.horizontal, 11)
                        .padding(.vertical, 7)
                        .background(isUser ? Color.accentColor.opacity(0.18) : Color.gray.opacity(0.14))
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                }
                if message.toolCount > 0 {
                    Text("инструменты: \(message.toolCount)")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
            }
            if !isUser { Spacer(minLength: 60) }
        }
        .frame(maxWidth: .infinity, alignment: isUser ? .trailing : .leading)
    }
}
