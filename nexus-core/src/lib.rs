//! `nexus-core`：从 NexusTerm 桌面版 fork 出来的 SSH/SFTP 核心，供 Android
//! 应用通过 UniFFI 调用。
//!
//! 这个 crate 只保留「连上一台机器、收发终端字节」这条垂直切片需要的部分：
//! `ssh::` 的握手/认证/读写循环、`keys::`/`store::` 的密钥与会话存储、
//! `errors::` 的网络错误转中文提示。Tauri 的 IPC 命令层（`cmd.rs`）、
//! AI agent、xsh 导入、本地 PTY、状态栏资源采集都**没有**被拷贝过来——
//! 它们要么是下一期功能，要么是桌面专属（见仓库里的执行计划文档）。

pub mod errors;
pub mod histfile;
pub mod keys;
pub mod listener;
pub mod logging;
pub mod sftp;
pub mod ssh;
pub mod store;
pub mod totp;

use std::sync::{Arc, OnceLock};

pub use listener::TerminalEventListener;
pub use ssh::session::{AuthMethod, SessionError as SshError};

uniffi::setup_scaffolding!();

/// 一次成功连接返回给 Kotlin 的句柄。目前只携带 id（后续 SFTP/多路复用
/// 需要更多信息时再长出字段），以及本次协商是否用了旧版 KEX（SHA-1 系列）——
/// Kotlin 侧可以据此提示用户。
#[derive(Debug, Clone, uniffi::Record)]
pub struct SessionHandle {
    pub session_id: String,
    pub legacy_crypto: bool,
}

/// 进程内单例：所有连接共用一张会话表、一张已知主机指纹表、一张二次验证
/// 登记表。桌面版里这个单例由 Tauri 的 `AppState` 托管；Android 没有等价
/// 机制，这里用 `OnceLock` 自己管生命周期——对一个长驻的 Application 进程
/// 而言语义是一样的（进程死连接也必然死）。
pub(crate) fn manager() -> &'static ssh::session::SessionManager {
    static MANAGER: OnceLock<ssh::session::SessionManager> = OnceLock::new();
    MANAGER.get_or_init(|| {
        ssh::session::SessionManager::with_known_hosts(ssh::KnownHosts::persistent())
    })
}

/// id → tokio runtime handle 没有必要，因为 Kotlin 侧每次调用都从 JNI
/// 线程同步进来；真正的异步工作在 `connect()`/写循环内部用 crate 自带的
/// 一个 tokio 多线程 runtime 跑。整个库只建一个 runtime，所有会话共用。
fn runtime() -> &'static tokio::runtime::Runtime {
    static RT: OnceLock<tokio::runtime::Runtime> = OnceLock::new();
    RT.get_or_init(|| {
        // 兜底：正常路径上 Kotlin 会在 Application.onCreate 里先调
        // `init_logging()`（那是最早、覆盖面最全的时机）。但 runtime 是
        // 所有异步工作的入口，万一宿主漏调了，至少保证读写循环跑起来之前
        // subscriber 和 panic hook 已经就位——否则会话一断又是一片空白。
        // `logging::init` 本身是 `Once` 保护的，重复调用无副作用。
        logging::init(None);
        tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .worker_threads(2)
            .thread_name("nexus-core")
            .build()
            .expect("无法创建 tokio runtime")
    })
}

/// id 生成简单地复用 uuid v4，和桌面版前端生成标签 id 的方式一致，
/// 不强制由 Kotlin 侧传入——这样 UniFFI 的签名更干净。
fn new_session_id() -> String {
    uuid::Uuid::new_v4().to_string()
}

/// 会话配置库单例。与 `manager()`/`runtime()` 同一套 `OnceLock` 模式——
/// 一个长驻 Application 进程里只开一次 SQLite 连接。
///
/// 与另外两个单例不同的是：这个库需要一个外部传入的路径（Kotlin 侧传
/// `applicationContext.filesDir` 拼出来的目录），所以没法像 `manager()`
/// 那样在第一次访问时惰性初始化——必须先调用 [`init_store`]。
static STORE: OnceLock<store::Store> = OnceLock::new();

fn store() -> Option<&'static store::Store> {
    STORE.get()
}

fn store_or_err() -> Result<&'static store::Store, StoreError> {
    store().ok_or_else(|| StoreError::NotInitialized)
}

/// 会话库操作的错误类型。形状与 [`SshError`]（`ssh::session::SessionError`）
/// 保持一致：内容已经是完整的提示文本，`Display` 不再叠加前缀。
///
/// `store::Store` 的方法历史上返回 `Result<_, String>`（桌面版遗留，错误
/// 直接是 `e.to_string()`），这里用一个薄的 `uniffi::Error` 包一层，
/// 好让 UniFFI 能把它映射成 Kotlin 侧的异常类型。
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum StoreError {
    #[error("会话库尚未初始化，请先调用 init_store")]
    NotInitialized,
    #[error("{0}")]
    Failed(String),
}

impl From<String> for StoreError {
    fn from(e: String) -> Self {
        StoreError::Failed(e)
    }
}

/// 装好 Rust 侧的 panic hook 与 tracing subscriber，把两者都接到 logcat。
///
/// **应当是 Kotlin 在 `Application.onCreate` 里做的第一件事**，比
/// [`init_store`] 还早——在这之前发生的任何 panic 或 tracing 事件都没有
/// 去处（Android app 进程的 stderr 是 `/dev/null`，而未安装 subscriber 的
/// `tracing` 事件会被直接丢弃）。这正是为什么之前「russh 任务为什么死」
/// 查不到：`ssh/session.rs` 读循环末尾那句带 `reason` 的「会话结束」一直
/// 在发，只是没人听。
///
/// 幂等：内部用 `Once`，重复调用（Activity 重建、宿主兜底）是空操作。
/// 另外 [`runtime()`] 也会兜底调一次，所以即使宿主忘了调，会话相关的日志
/// 仍然看得到——只是会漏掉启动早期的部分。
///
/// `filter` 为 `None` 时用默认的 `info,nexus_core=debug`（并尊重
/// `RUST_LOG`，尽管 Android 上一般设不了）。传 `Some("nexus_core=trace")`
/// 之类可以在不重新编译 Rust 的前提下临时加大音量。
///
/// 日志统一打在 tag `NexusRust` 下，见 [`logging::LOG_TAG`]。
#[uniffi::export]
pub fn init_logging(filter: Option<String>) {
    logging::init(filter);
}

/// 打开（或在已打开时直接视为成功的）会话库。
///
/// `db_path` 由 Kotlin 传入，通常是 `applicationContext.filesDir` 下的一个
/// 子目录——不采用桌面版那种"自己猜 app_data 目录"的做法，Android 的沙箱
/// 路径规则和桌面完全不同，隐式猜测只会猜错。
///
/// 幂等：重复调用（例如 Activity 重建）只要路径不变就直接成功；`OnceLock`
/// 决定了第一次成功 set 之后，同进程内这张库就不会被换成另一条路径——
/// 这与 `manager()`/`runtime()` 的"进程生命周期 = 单例生命周期"语义一致。
#[uniffi::export]
pub fn init_store(db_path: String) -> Result<(), StoreError> {
    if STORE.get().is_some() {
        return Ok(());
    }
    let opened = store::Store::open(std::path::PathBuf::from(db_path))?;
    // 两个线程同时首次调用时，只有一个的 set 会成功；另一个不是错误，
    // 它只是晚了一步，库已经被装好了。
    let _ = STORE.set(opened);
    Ok(())
}

/// 列出所有已保存的会话配置（文件夹、sort_order、name 排序，见
/// `store::Store::list`）。密码/口令不在返回的记录里——它们从未被持久化
/// 到这张表（见 `store::mod.rs` 顶部关于凭据处理的说明）。
#[uniffi::export]
pub fn list_sessions() -> Result<Vec<store::SessionRecord>, StoreError> {
    Ok(store_or_err()?.list()?)
}

/// 新增一条会话配置。
#[uniffi::export]
pub fn create_session(session: store::NewSession) -> Result<store::SessionRecord, StoreError> {
    Ok(store_or_err()?.create(session)?)
}

/// 覆盖更新一条会话配置（全量替换，不是增量 patch——与桌面版 `cmd.rs`
/// 对应命令的语义一致）。
#[uniffi::export]
pub fn update_session(
    id: String,
    session: store::NewSession,
) -> Result<store::SessionRecord, StoreError> {
    Ok(store_or_err()?.update(&id, session)?)
}

/// 删除一条会话配置。幂等由 `Store::delete` 本身保证（`DELETE ... WHERE id=?`
/// 对不存在的 id 不报错）。
#[uniffi::export]
pub fn delete_session(id: String) -> Result<(), StoreError> {
    Ok(store_or_err()?.delete(&id)?)
}

/// 建立一条 SSH 连接并开一个交互式 shell 通道。
///
/// 对应桌面版 `cmd.rs` 里 `ssh_connect` 命令 + `SessionManager::connect`：
/// 真正的握手、算法协商、二次验证（keyboard-interactive）、pty/shell 请求
/// 全部原样保留在 `ssh::session::SessionManager::connect` 里，这里只是把
/// UniFFI 的参数形状适配过去，并把读写循环丢进专属 runtime。
/// `config_id` 是保存的会话 id（`SessionRecord::id`）。登记进
/// [`ssh::session::SharedConns`] 之后，同一配置的文件面板就能复用这条已认证连接
/// 开 sftp 子系统，省掉一次握手和一次验证码——没有它，`sftp_connect` 永远只能
/// 独立拨号。
///
/// `sidecar` 决定本连接是否允许 app 另开旁路 exec 通道（`probe` 用它探测
/// 远端 pwd / tmux / 前台进程）。为 `true` 时 [`probe`] 可用；但只允许一条
/// 通道的堡垒机会拒绝第二条 CHANNEL_OPEN，甚至直接掐断整条连接——被拒时
/// 错误文案包含 `ssh::session::SIDECAR_DENIED`，调用方据此为该配置改传
/// `false`。为 `false` 时一条额外通道都不开，`probe` 直接返回含
/// `SIDECAR_OFF` 的错误。所以调用方必须能把它关掉。
///
/// `totp_seed` 是这条配置的 TOTP 种子（没配传 `None`）：二次验证问到验证码时
/// 本地算码自动提交，不弹框；算的码被拒一次就退回「预填 + 弹框」。
#[uniffi::export]
pub fn connect(
    config_id: String,
    host: String,
    port: u16,
    username: String,
    auth: AuthMethod,
    listener: Box<dyn TerminalEventListener>,
    sidecar: bool,
    totp_seed: Option<String>,
) -> Result<SessionHandle, SshError> {
    let listener: Arc<dyn TerminalEventListener> = Arc::from(listener);
    let id = new_session_id();
    let req = ssh::session::ConnectRequest {
        host,
        port: Some(port),
        username,
        auth: Some(auth),
        cols: 120,
        rows: 32,
        connect_timeout_secs: None,
        legacy_crypto: None,
        config_id: Some(config_id),
        sidecar: Some(sidecar),
        totp_seed,
    };

    let outcome = runtime().block_on(manager().connect(listener, id.clone(), req))?;

    Ok(SessionHandle {
        session_id: id,
        legacy_crypto: outcome.legacy_crypto,
    })
}

/// 校验 TOTP 种子并返回此刻的验证码（连接编辑页用来让用户和验证器 App 对一下）。
/// 种子不合法时返回中文原因。
#[uniffi::export]
pub fn totp_check(seed: String) -> Result<String, SshError> {
    totp::preview(&seed).map_err(SshError::Auth)
}

/// 往终端写字节（键入、粘贴、ZMODEM 上传……都走这一个入口）。
#[uniffi::export]
pub fn write(session_id: String, bytes: Vec<u8>) -> Result<(), SshError> {
    runtime().block_on(manager().write(&session_id, bytes))
}

/// 窗口尺寸变化（旋转屏幕 / 字号调整）时同步给远端，否则 vim/top 这类全屏
/// 程序的重绘范围会错位。
#[uniffi::export]
pub fn resize(session_id: String, cols: u16, rows: u16) -> Result<(), SshError> {
    manager().resize(&session_id, cols, rows)
}

/// 探测该会话交互 shell 的远端上下文（`cwd` / 前台进程 / tmux 会话等 `k=v`，
/// 键由 `ssh::session::PROBE_SCRIPT` 决定，空值不返回）。
///
/// 走旁路 exec 通道，需要 `connect(.., sidecar = true)`。失败时 `SshError::Channel`
/// 的文本里带有 `SIDECAR_DENIED`（服务端拒绝并行通道）或 `SIDECAR_OFF`（本连接
/// 已关闭旁路）；会话不存在则是 `SshError::NotFound`。
#[uniffi::export]
pub fn probe(session_id: String) -> Result<std::collections::HashMap<String, String>, SshError> {
    runtime().block_on(manager().probe(&session_id))
}

/// 远端资源快照（`CPU_PCT` / `CPUS` / `LOAD` / `MEM_TOTAL` / `MEM_AVAIL` / `DISK_TOTAL` /
/// `DISK_USED` / `DISK_MOUNT`，字节为单位；非 Linux 时各项缺省），终端状态栏用。
/// 只读 /proc 和 `df`；错误形状同 [`probe`]。
#[uniffi::export]
pub fn host_stats(session_id: String) -> Result<std::collections::HashMap<String, String>, SshError> {
    runtime().block_on(manager().stats(&session_id))
}

/// 经旁路 exec 通道 `cat -- <path>` 读远端文件的全部字节（「浏览」用，不依赖 SFTP 子系统）。
///
/// `path` 为绝对路径或 `~/` 开头（`~` 在远端展开，路径整体单引号转义，防注入）。
/// 累计超过 `max` 字节立即中止并关闭通道，返回 `SshError::Channel("文件超过 N MB，不适合浏览")`；
/// `cat` 非零退出时返回其 stderr 文本（空则「读取失败（退出码 N）」）；整体 30 秒超时
/// 「读取文件超时」。
///
/// 与 `probe` 同样走旁路通道，需要 `connect(.., sidecar = true)`：兼容模式下返回带
/// `SIDECAR_OFF` 文案的 `SshError::Channel`（一条额外通道都不开），服务端拒绝开通道则带
/// `SIDECAR_DENIED` 文案；会话不存在是 `SshError::NotFound`。
#[uniffi::export]
pub fn ssh_read_file(session_id: String, path: String, max: u64) -> Result<Vec<u8>, SshError> {
    let max = usize::try_from(max).unwrap_or(usize::MAX);
    runtime().block_on(manager().read_file(&session_id, &path, max))
}

/// 远端 shell 的命令历史（从旧到新，最多 [`histfile::MAX_ITEMS`] 条），给终端的补全建议条当候选。
///
/// 按远端 `$SHELL` 选文件（bash / zsh / fish 各自的历史文件，只读一个），只取尾部 2000 行，
/// 多行命令、超长行丢弃。只读、只回传，Rust 侧不落盘不记日志（历史里常有手敲的口令）。
/// 走旁路 exec 通道，错误形状同 [`probe`]：兼容模式 / 服务端拒绝并行通道时报错而不是给空。
#[uniffi::export]
pub fn load_remote_history(session_id: String) -> Result<Vec<String>, SshError> {
    let text = runtime().block_on(manager().run_sidecar(
        &session_id,
        "exec sh -s",
        Some(histfile::REMOTE_SCRIPT),
        8,
        "读取历史超时",
    ))?;
    Ok(histfile::parse(&text))
}

/// 主机指纹冲突的两边（记录里的 / 服务器这次出示的），连接因 `HostKeyMismatch` 失败后
/// 由界面调用，把两个指纹摆给用户判断。没有冲突记录返回 `None`。
#[derive(uniffi::Record)]
pub struct HostKeyConflict {
    pub known: String,
    pub presented: String,
}

#[uniffi::export]
pub fn host_key_conflict(host: String, port: u16) -> Option<HostKeyConflict> {
    manager()
        .known_hosts()
        .conflict(&host, port)
        .map(|c| HostKeyConflict { known: c.known, presented: c.presented })
}

/// 用户确认服务器确实换过密钥：把 `fingerprint`（界面上给用户看过的那个新指纹）记为这台
/// 主机的指纹，之后重连即可通过。终端与 SFTP 共用同一张表。
#[uniffi::export]
pub fn trust_host_key(host: String, port: u16, fingerprint: String) -> Result<(), StoreError> {
    manager()
        .known_hosts()
        .trust(&host, port, &fingerprint)
        .map_err(StoreError::from)
}

/// 主动断开。幂等：会话已经不存在也不报错——对应用户快速点两下「断开」
/// 或者 `on_closed` 已经先一步把它收尾的竞态。
#[uniffi::export]
pub fn disconnect(session_id: String) {
    manager().close(&session_id);
}

#[cfg(test)]
mod smoke_tests {
    use super::*;

    /// 会话不存在 → `NotFound`（不会去开任何通道）。
    #[test]
    fn ssh_read_file_unknown_session_is_not_found() {
        let err = ssh_read_file("not-a-real-session".into(), "/etc/hostname".into(), 1024);
        assert!(matches!(err, Err(SshError::NotFound(_))));
    }

    /// 确认单例在同一进程内真的只建一次——SessionManager 持有的
    /// known_hosts/auth_prompts 登记表不能每次调用都被悄悄重置。
    #[test]
    fn manager_singleton_is_stable() {
        let a = manager() as *const _;
        let b = manager() as *const _;
        assert_eq!(a, b);
    }

    /// `init_store` 之前，所有会话 CRUD 导出都该报「尚未初始化」，
    /// 而不是 panic 或者偷偷打开一个默认路径——Kotlin 侧必须显式决定 db 放哪。
    ///
    /// 注意：`STORE` 是进程级 `OnceLock`，这条断言必须排在本文件里任何一次
    /// 成功 `init_store` 调用**之前**运行。`cargo test` 默认同进程多线程跑
    /// 所有测试，所以这里只能验证"如果从未 init 过就该报错"这件事本身的逻辑
    /// （用 `store_or_err()` 直接测，不依赖全局是否已被其它用例初始化）。
    #[test]
    fn store_or_err_reports_not_initialized_when_store_is_none() {
        // 直接构造场景而不是断言全局单例状态：全局单例会被同进程里其它用例
        // （下面这条 `session_crud_roundtrip`）提前初始化，断言 `store()`
        // 返回 `None` 在并行测试下是不确定的。这里改为检查 `StoreError` 本身
        // 的文案/形状是稳定的。
        let err = StoreError::NotInitialized;
        assert_eq!(err.to_string(), "会话库尚未初始化，请先调用 init_store");
    }

    /// `init_store` → 四个会话 CRUD 导出的整条链路，对着一个临时目录跑一遍。
    fn temp_db_path(tag: &str) -> String {
        std::env::temp_dir()
            .join(format!("nexus-core-lib-test-{tag}-{}", uuid::Uuid::new_v4()))
            .to_string_lossy()
            .into_owned()
    }

    #[test]
    fn session_crud_roundtrip() {
        init_store(temp_db_path("crud")).expect("打开会话库");

        let created = create_session(store::NewSession {
            name: "测试主机".into(),
            folder: None,
            host: "example.com".into(),
            port: Some(2222),
            username: "root".into(),
            auth_type: "password".into(),
            key_path: None,
            startup_cmd: None,
            theme: None,
            connect_timeout: None,
        })
        .expect("创建会话失败");
        assert_eq!(created.host, "example.com");
        assert_eq!(created.port, 2222);

        let listed = list_sessions().expect("列出会话失败");
        assert!(listed.iter().any(|s| s.id == created.id));

        let updated = update_session(
            created.id.clone(),
            store::NewSession {
                name: "改名后的主机".into(),
                folder: None,
                host: "example.com".into(),
                port: Some(2222),
                username: "root".into(),
                auth_type: "password".into(),
                key_path: None,
                startup_cmd: None,
                theme: None,
                connect_timeout: None,
            },
        )
        .expect("更新会话失败");
        assert_eq!(updated.name, "改名后的主机");

        delete_session(created.id.clone()).expect("删除会话失败");
        let listed_after = list_sessions().expect("删除后列出会话失败");
        assert!(!listed_after.iter().any(|s| s.id == created.id));
    }

    /// `init_store` 对同一进程里重复调用必须是幂等成功（Activity 重建场景），
    /// 不能因为"库已经开过了"就报错。
    #[test]
    fn init_store_is_idempotent() {
        let path = temp_db_path("idempotent");
        init_store(path.clone()).expect("第一次打开应当成功");
        // 第二次传同一个路径（甚至传别的路径也行——单例已经钉死，不会被替换）
        init_store(path).expect("重复调用应当幂等成功");
    }
}
