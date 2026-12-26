//! 本机请求贯穿唤醒和多次 prepare，不使用线上 HandoffId。
use std::sync::{Arc, Mutex, PoisonError, mpsc::Sender};
use std::time::Instant;

use serde::Serialize;

use super::Coordinator;
use crate::event::Event;
use crate::ids::{DeviceId, InputCode};
use crate::{Error, Result};

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Phase {
    #[default]
    Idle,
    Queued,
    Checking,
    Waking,
    Reconnecting,
    Preparing,
    Switching,
    Confirming,
    Receiving,
    Completed,
    Received,
    OfflineRequested,
    SelectingHdmi1,
    Hdmi1Requested,
    Failed,
    Stopped,
}

impl Phase {
    fn busy(self) -> bool {
        matches!(
            self,
            Self::Queued
                | Self::Checking
                | Self::Waking
                | Self::Reconnecting
                | Self::Preparing
                | Self::Switching
                | Self::Confirming
                | Self::Receiving
                | Self::SelectingHdmi1
        )
    }
}

#[derive(Clone, Debug, Default, Serialize)]
pub struct HandoffProgress {
    pub revision: u64,
    pub request: u64,
    pub target: Option<DeviceId>,
    pub phase: Phase,
    pub busy: bool,
    pub message: Option<String>,
    #[serde(skip)]
    next_check: u64,
    #[serde(skip)]
    pub(super) checked: u64,
}

impl HandoffProgress {
    fn update(&mut self, phase: Phase, message: Option<&str>) {
        self.revision += 1;
        self.phase = phase;
        self.busy = phase.busy();
        self.message = message.map(str::to_owned);
    }
}

#[derive(Clone)]
pub struct HandoffControl {
    events: Sender<Event>,
    progress: Arc<Mutex<HandoffProgress>>,
    hdmi1: Option<InputCode>,
}

impl HandoffControl {
    pub fn snapshot(&self) -> HandoffProgress {
        self.progress
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .clone()
    }

    /// 在入队前占位，覆盖协调器同步读取 DDC 或发送唤醒信号的时间。
    pub fn request(&self, target: Option<DeviceId>) -> Result<HandoffProgress> {
        let mut current = self.progress.lock().unwrap_or_else(PoisonError::into_inner);
        if current.busy {
            return Ok(current.clone());
        }
        self.enqueue(&mut current, target)
    }

    /// 供外部控制器使用。过期或繁忙时不能把已有任务认领为本次请求。
    pub fn request_if_idle(
        &self,
        target: DeviceId,
        revision: u64,
    ) -> Result<Option<HandoffProgress>> {
        let mut current = self.progress.lock().unwrap_or_else(PoisonError::into_inner);
        if current.busy || current.revision != revision {
            return Ok(None);
        }
        self.enqueue(&mut current, Some(target)).map(Some)
    }

    pub fn hdmi1_preset(&self) -> Option<InputCode> {
        self.hdmi1
    }

    pub fn request_hdmi1(&self, revision: u64) -> Result<Option<HandoffProgress>> {
        let mut current = self.progress.lock().unwrap_or_else(PoisonError::into_inner);
        if self.hdmi1.is_none() || current.busy || current.revision != revision {
            return Ok(None);
        }
        let event = Event::SelectHdmi1 {
            request: current.request + 1,
            expires: Instant::now() + std::time::Duration::from_secs(2),
        };
        self.reserve(&mut current, None, event).map(Some)
    }

    pub fn prepare_display(&self, revision: u64) -> Result<bool> {
        let current = self.progress.lock().unwrap_or_else(PoisonError::into_inner);
        if current.busy || current.phase == Phase::Stopped || current.revision != revision {
            return Ok(false);
        }
        self.events
            .send(Event::PrepareDisplay {
                revision,
                expires: Instant::now() + std::time::Duration::from_secs(2),
            })
            .map_err(|_| Error::Config("交棒服务已停止".into()))?;
        Ok(true)
    }

    pub fn check_position(&self) -> Result<u64> {
        let mut current = self.progress.lock().unwrap_or_else(PoisonError::into_inner);
        if current.busy || current.phase == Phase::Stopped {
            return Err(Error::Config("正在切换，稍后再确认画面".into()));
        }
        current.next_check += 1;
        self.events
            .send(Event::CheckPosition(current.next_check))
            .map_err(|_| Error::Config("交棒服务已停止".into()))?;
        Ok(current.next_check)
    }

    pub fn checked(&self, ticket: u64) -> bool {
        self.progress
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .checked
            >= ticket
    }

    fn enqueue(
        &self,
        current: &mut HandoffProgress,
        target: Option<DeviceId>,
    ) -> Result<HandoffProgress> {
        let event = target.clone().map_or(Event::Hotkey, Event::HandoffTo);
        self.reserve(current, target, event)
    }

    fn reserve(
        &self,
        current: &mut HandoffProgress,
        target: Option<DeviceId>,
        event: Event,
    ) -> Result<HandoffProgress> {
        if current.phase == Phase::Stopped || self.events.send(event).is_err() {
            return Err(Error::Config("交棒服务已停止".into()));
        }
        current.target = target;
        current.request += 1;
        current.update(Phase::Queued, None);
        Ok(current.clone())
    }
}

impl Coordinator {
    pub fn handoff_control(&self, events: Sender<Event>) -> HandoffControl {
        HandoffControl {
            events,
            progress: self.progress.clone(),
            hdmi1: self.config.hdmi1_preset(),
        }
    }

    fn publish(&mut self, phase: Phase, target: Option<DeviceId>, message: Option<&str>) {
        let now = Instant::now();
        let mut current = self.progress.lock().unwrap_or_else(PoisonError::into_inner);
        if matches!(phase, Phase::Checking | Phase::Receiving) {
            if current.phase != Phase::Queued {
                current.request += 1;
            }
            current.target = target;
            log::info!(
                "交棒请求 {} {:?}，目标 {:?}",
                current.request,
                phase,
                current.target
            );
        } else {
            log::info!(
                "交棒请求 {} {:?} → {:?}，上一阶段耗时 {} ms",
                current.request,
                current.phase,
                phase,
                now.duration_since(self.phase_started).as_millis()
            );
        }
        self.phase_started = now;
        current.update(phase, message);
        let snapshot = current.clone();
        drop(current);
        self.ports.notifier.handoff_changed(&snapshot);
    }

    pub(super) fn begin(&mut self, phase: Phase, target: Option<DeviceId>) {
        self.publish(phase, target, None);
    }

    pub(super) fn advance(&mut self, phase: Phase) {
        self.publish(phase, None, None);
    }

    pub(super) fn finish(&mut self, phase: Phase, message: &str) {
        self.publish(phase, None, Some(message));
        log::info!("{message}");
    }

    pub(super) fn fail(&mut self, message: &str) {
        self.finish(Phase::Failed, message);
    }
}
