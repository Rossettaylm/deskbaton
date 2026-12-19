//! deskbaton：无界面的常驻 agent，供调试或不需要面板时使用。与面板 deskbaton-gui 不要同时运行。

use baton_core::coordinator::HandoffControl;
use std::io::BufRead;
use std::path::PathBuf;
use std::process::ExitCode;
use std::thread;

use baton_agent::{Agent, Options, control, data_dir_of, hotkey, lab, load_config};
use baton_core::config::default_config_path;
use baton_core::event::Event;
use baton_core::ports::Notifier;
use baton_core::{Error, Result};
use clap::Parser;

#[derive(Parser)]
#[command(
    name = "deskbaton",
    version,
    about = "DeskBaton：一台显示器、多台电脑，一键交棒"
)]
struct Args {
    #[command(subcommand)]
    command: Option<baton_agent::dispatch::Command>,
    #[arg(long, conflicts_with_all = ["config", "stdin", "debug_control"], help = "运行隔离的双端调试实例")]
    lab: bool,
    #[arg(long, help = "允许当前用户通过 deskbaton-cli debug 调试")]
    debug_control: bool,
    /// 配置文件路径，默认为平台配置目录下的 DeskBaton/config.toml
    #[arg(long)]
    config: Option<PathBuf>,
    /// 从标准输入触发交棒：每输入一行（回车）相当于按一次热键
    #[arg(long)]
    stdin: bool,
}

struct ConsoleNotifier;

impl Notifier for ConsoleNotifier {
    fn notify(&self, message: &str) {
        eprintln!("[DeskBaton] {message}");
    }
}

fn main() -> ExitCode {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info")).init();
    match run(Args::parse()) {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("错误：{e}");
            ExitCode::FAILURE
        }
    }
}

fn run(args: Args) -> Result<()> {
    if let Some(command) = args.command {
        return command.run(args.lab);
    }
    let path = match args.config {
        Some(path) => path,
        None => default_config_path()?,
    };
    let config = if args.lab {
        lab::config()
    } else {
        load_config(&path, false)?
    };
    let hotkey = hotkey::parse(&config.hotkey)?;
    let (stop, stopped) = std::sync::mpsc::channel();
    let options = Options {
        config,
        data_dir: data_dir_of(&path),
        notifier: Box::new(ConsoleNotifier),
        observer: None,
        file_observer: None,
        on_stopped: Box::new(move || {
            if args.lab {
                let _ = stop.send(());
            } else {
                std::process::exit(0);
            }
        }),
    };
    let agent = if args.lab {
        lab::start(options, lab::Monitor::default())?
    } else {
        log::info!("使用配置 {}", path.display());
        Agent::start(options)?
    };

    let shutdown = agent.events();
    ctrlc::set_handler(move || {
        let _ = shutdown.send(Event::Shutdown);
    })
    .map_err(|e| Error::Config(format!("无法注册退出信号处理：{e}")))?;
    if args.stdin {
        spawn_stdin_trigger(agent.handoffs());
    }
    let handoffs = agent.handoffs();
    let _dispatch = baton_agent::dispatch::start(&agent, args.lab)?;
    let agent = std::sync::Arc::new(agent);
    let _server = if args.debug_control || args.lab {
        let agent = agent.clone();
        Some(control::Server::start(
            &control::directory(args.lab)?,
            move |action| agent.debug(action),
        )?)
    } else {
        None
    };
    if args.lab {
        return stopped
            .recv()
            .map_err(|_| Error::Config("测试服务结束".into()));
    }
    hotkey::run_main_loop(hotkey, handoffs)
}

fn spawn_stdin_trigger(handoffs: HandoffControl) {
    thread::spawn(move || {
        eprintln!("[DeskBaton] 按回车交棒");
        for line in std::io::stdin().lock().lines() {
            if line.is_err() || handoffs.request(None).is_err() {
                break;
            }
        }
    });
}
