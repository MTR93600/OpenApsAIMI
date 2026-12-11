// Medtrum driver core - MTRDIAB
//! The lists of the protocol. Kotlin: `comm/enums/*.kt`.
//!
//! Where Kotlin reads a list entry by its position (`enumValues<BasalType>()[byte]`), the
//! position is the number on the wire, so the order of every list here is the Kotlin order.

/// The op code of each command that this crate can build. Kotlin: `CommandType`, without the
/// three entries that the Kotlin driver never sends (`POLL_PATCH` 30, `READ_BOLUS_STATE` 34,
/// `SET_BOLUS_MOTOR` 36).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum OpCode {
    Synchronize = 3,
    Subscribe = 4,
    Authorize = 5,
    GetDeviceType = 6,
    SetTime = 10,
    GetTime = 11,
    SetTimeZone = 12,
    Prime = 16,
    Activate = 18,
    SetBolus = 19,
    CancelBolus = 20,
    SetBasalProfile = 21,
    SetTempBasal = 24,
    CancelTempBasal = 25,
    ResumePump = 29,
    StopPatch = 31,
    SetPatch = 35,
    GetRecord = 99,
    ClearAlarm = 115,
}

impl OpCode {
    /// The byte on the wire.
    #[must_use]
    pub const fn code(self) -> u8 {
        self as u8
    }
}

/// The state of the pump, the first byte of a notification. Kotlin: `MedtrumPumpState`.
///
/// The order is the Kotlin order, and it is also the order of the byte values, so `<` and `>`
/// give what the Kotlin comparisons give.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
#[repr(u8)]
pub enum PumpState {
    None = 0,
    Idle = 1,
    Filled = 2,
    Priming = 3,
    Primed = 4,
    Ejecting = 5,
    Ejected = 6,
    Active = 32,
    ActiveAlt = 33,
    LowBgSuspended = 64,
    LowBgSuspended2 = 65,
    AutoSuspended = 66,
    HourlyMaxSuspended = 67,
    DailyMaxSuspended = 68,
    Suspended = 69,
    Paused = 70,
    Occlusion = 96,
    Expired = 97,
    ReservoirEmpty = 98,
    PatchFault = 99,
    PatchFault2 = 100,
    BaseFault = 101,
    BatteryOut = 102,
    NoCalibration = 103,
    Stopped = 128,
}

impl PumpState {
    /// Every state, in the Kotlin order.
    pub const ALL: [PumpState; 25] = [
        PumpState::None,
        PumpState::Idle,
        PumpState::Filled,
        PumpState::Priming,
        PumpState::Primed,
        PumpState::Ejecting,
        PumpState::Ejected,
        PumpState::Active,
        PumpState::ActiveAlt,
        PumpState::LowBgSuspended,
        PumpState::LowBgSuspended2,
        PumpState::AutoSuspended,
        PumpState::HourlyMaxSuspended,
        PumpState::DailyMaxSuspended,
        PumpState::Suspended,
        PumpState::Paused,
        PumpState::Occlusion,
        PumpState::Expired,
        PumpState::ReservoirEmpty,
        PumpState::PatchFault,
        PumpState::PatchFault2,
        PumpState::BaseFault,
        PumpState::BatteryOut,
        PumpState::NoCalibration,
        PumpState::Stopped,
    ];

    /// The byte on the wire.
    #[must_use]
    pub const fn byte(self) -> u8 {
        self as u8
    }

    /// Kotlin: `MedtrumPumpState.fromByte`, which throws for a byte that is not in the list.
    /// Here `None` for such a byte.
    #[must_use]
    pub fn from_byte(byte: u8) -> Option<Self> {
        Self::ALL.iter().copied().find(|state| state.byte() == byte)
    }

    /// Kotlin: `isSuspendedByPump()`, which is `this in LOW_BG_SUSPENDED..SUSPENDED`.
    #[must_use]
    pub fn is_suspended_by_pump(self) -> bool {
        (PumpState::LowBgSuspended..=PumpState::Suspended).contains(&self)
    }
}

/// The kind of basal that runs. Kotlin: `BasalType`. The number on the wire is the position.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
#[repr(u8)]
pub enum BasalType {
    None = 0,
    Standard,
    Exercise,
    Holiday,
    ProgramA,
    ProgramB,
    AbsoluteTemp,
    RelativeTemp,
    ProgramC,
    ProgramD,
    Sick,
    Auto,
    New,
    SuspendLowGlucose,
    SuspendPredictLowGlucose,
    SuspendAuto,
    SuspendMoreThanMaxPerHour,
    SuspendMoreThanMaxPerDay,
    SuspendManual,
    SuspendKeyLost,
    StopOcclusion,
    StopExpired,
    StopEmpty,
    StopPatchFault,
    StopPatchFault2,
    StopBaseFault,
    StopDiscard,
    StopBatteryEmpty,
    Stop,
    PauseInterrupt,
    Prime,
    AutoModeStart,
    AutoModeExit,
    AutoModeTarget100,
    AutoModeTarget110,
    AutoModeTarget120,
    AutoModeBreakfast,
    AutoModeLunch,
    AutoModeDinner,
    AutoModeSnack,
    AutoModeExerciseStart,
    AutoModeExerciseExit,
}

impl BasalType {
    /// Every type, in the Kotlin order.
    pub const ALL: [BasalType; 42] = [
        BasalType::None,
        BasalType::Standard,
        BasalType::Exercise,
        BasalType::Holiday,
        BasalType::ProgramA,
        BasalType::ProgramB,
        BasalType::AbsoluteTemp,
        BasalType::RelativeTemp,
        BasalType::ProgramC,
        BasalType::ProgramD,
        BasalType::Sick,
        BasalType::Auto,
        BasalType::New,
        BasalType::SuspendLowGlucose,
        BasalType::SuspendPredictLowGlucose,
        BasalType::SuspendAuto,
        BasalType::SuspendMoreThanMaxPerHour,
        BasalType::SuspendMoreThanMaxPerDay,
        BasalType::SuspendManual,
        BasalType::SuspendKeyLost,
        BasalType::StopOcclusion,
        BasalType::StopExpired,
        BasalType::StopEmpty,
        BasalType::StopPatchFault,
        BasalType::StopPatchFault2,
        BasalType::StopBaseFault,
        BasalType::StopDiscard,
        BasalType::StopBatteryEmpty,
        BasalType::Stop,
        BasalType::PauseInterrupt,
        BasalType::Prime,
        BasalType::AutoModeStart,
        BasalType::AutoModeExit,
        BasalType::AutoModeTarget100,
        BasalType::AutoModeTarget110,
        BasalType::AutoModeTarget120,
        BasalType::AutoModeBreakfast,
        BasalType::AutoModeLunch,
        BasalType::AutoModeDinner,
        BasalType::AutoModeSnack,
        BasalType::AutoModeExerciseStart,
        BasalType::AutoModeExerciseExit,
    ];

    /// The number on the wire: the position in the Kotlin list.
    #[must_use]
    pub const fn index(self) -> u8 {
        self as u8
    }

    /// Kotlin: `enumValues<BasalType>()[index]`, which throws for 42 and more. Here `None`.
    #[must_use]
    pub fn from_index(index: u8) -> Option<Self> {
        Self::ALL.get(usize::from(index)).copied()
    }

    /// Kotlin: `isTempBasal()`.
    #[must_use]
    pub fn is_temp_basal(self) -> bool {
        self == BasalType::AbsoluteTemp || self == BasalType::RelativeTemp
    }

    /// Kotlin: `isSuspendedByPump()`, which is `this in SUSPEND_LOW_GLUCOSE..STOP`.
    #[must_use]
    pub fn is_suspended_by_pump(self) -> bool {
        (BasalType::SuspendLowGlucose..=BasalType::Stop).contains(&self)
    }

    /// Kotlin: `BasalType.fromBasalEndReason`. The table is copied line by line; an end reason
    /// that the Kotlin `when` does not name gives `None`.
    #[must_use]
    pub fn from_end_reason(reason: BasalEndReason) -> Self {
        match reason {
            BasalEndReason::SuspendLowGlucose => BasalType::SuspendLowGlucose,
            BasalEndReason::SuspendPredictLowGlucose => BasalType::SuspendPredictLowGlucose,
            BasalEndReason::SuspendAuto => BasalType::SuspendAuto,
            BasalEndReason::SuspendMoreThanMaxPerHour => BasalType::SuspendMoreThanMaxPerHour,
            BasalEndReason::SuspendMoreThanMaxPerDay => BasalType::SuspendMoreThanMaxPerDay,
            BasalEndReason::SuspendManual => BasalType::SuspendManual,
            BasalEndReason::StopOcclusion => BasalType::StopOcclusion,
            BasalEndReason::StopExpired => BasalType::StopExpired,
            BasalEndReason::StopEmpty => BasalType::StopEmpty,
            BasalEndReason::StopPatchFault => BasalType::StopPatchFault,
            BasalEndReason::StopPatchFault2 => BasalType::StopPatchFault2,
            BasalEndReason::StopBaseFault => BasalType::StopBaseFault,
            BasalEndReason::StopPatchBatteryEmpty => BasalType::StopBatteryEmpty,
            BasalEndReason::StopMagSensorNoCalibration => BasalType::Stop,
            BasalEndReason::StopLowBattery => BasalType::Stop,
            BasalEndReason::StopAutoExit => BasalType::Stop,
            BasalEndReason::StopCancel => BasalType::Stop,
            BasalEndReason::StopLowSuperCapacitor => BasalType::Stop,
            BasalEndReason::StopDiscard => BasalType::StopDiscard,
            BasalEndReason::Success
            | BasalEndReason::Stop
            | BasalEndReason::PauseInterrupt
            | BasalEndReason::AutoModeExit
            | BasalEndReason::AutoModeExitMinDeliveryTooLong
            | BasalEndReason::AutoModeExitNoGlucose3Hour
            | BasalEndReason::AutoModeExitMaxDeliveryTooLong => BasalType::None,
        }
    }
}

/// Why a basal ended, in a basal record. Kotlin: `BasalEndReason`. The number on the wire is
/// the position.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
#[repr(u8)]
pub enum BasalEndReason {
    Success = 0,
    SuspendLowGlucose,
    SuspendPredictLowGlucose,
    SuspendAuto,
    SuspendMoreThanMaxPerHour,
    SuspendMoreThanMaxPerDay,
    SuspendManual,
    StopOcclusion,
    StopExpired,
    StopEmpty,
    StopPatchFault,
    StopPatchFault2,
    StopBaseFault,
    StopPatchBatteryEmpty,
    StopMagSensorNoCalibration,
    Stop,
    StopLowBattery,
    StopAutoExit,
    StopCancel,
    StopLowSuperCapacitor,
    StopDiscard,
    PauseInterrupt,
    AutoModeExit,
    AutoModeExitMinDeliveryTooLong,
    AutoModeExitNoGlucose3Hour,
    AutoModeExitMaxDeliveryTooLong,
}

impl BasalEndReason {
    /// Every reason, in the Kotlin order.
    pub const ALL: [BasalEndReason; 26] = [
        BasalEndReason::Success,
        BasalEndReason::SuspendLowGlucose,
        BasalEndReason::SuspendPredictLowGlucose,
        BasalEndReason::SuspendAuto,
        BasalEndReason::SuspendMoreThanMaxPerHour,
        BasalEndReason::SuspendMoreThanMaxPerDay,
        BasalEndReason::SuspendManual,
        BasalEndReason::StopOcclusion,
        BasalEndReason::StopExpired,
        BasalEndReason::StopEmpty,
        BasalEndReason::StopPatchFault,
        BasalEndReason::StopPatchFault2,
        BasalEndReason::StopBaseFault,
        BasalEndReason::StopPatchBatteryEmpty,
        BasalEndReason::StopMagSensorNoCalibration,
        BasalEndReason::Stop,
        BasalEndReason::StopLowBattery,
        BasalEndReason::StopAutoExit,
        BasalEndReason::StopCancel,
        BasalEndReason::StopLowSuperCapacitor,
        BasalEndReason::StopDiscard,
        BasalEndReason::PauseInterrupt,
        BasalEndReason::AutoModeExit,
        BasalEndReason::AutoModeExitMinDeliveryTooLong,
        BasalEndReason::AutoModeExitNoGlucose3Hour,
        BasalEndReason::AutoModeExitMaxDeliveryTooLong,
    ];

    /// The number on the wire: the position in the Kotlin list.
    #[must_use]
    pub const fn index(self) -> u8 {
        self as u8
    }

    /// Kotlin: `enumValues<BasalEndReason>().getOrNull(index)`.
    #[must_use]
    pub fn from_index(index: u8) -> Option<Self> {
        Self::ALL.get(usize::from(index)).copied()
    }

    /// Kotlin: `isSuspendedByPump()`, which is `this in SUSPEND_LOW_GLUCOSE..STOP_DISCARD`.
    #[must_use]
    pub fn is_suspended_by_pump(self) -> bool {
        (BasalEndReason::SuspendLowGlucose..=BasalEndReason::StopDiscard).contains(&self)
    }
}

/// The kind of bolus in a bolus record. Kotlin: `BolusType`. The number on the wire is the
/// position.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum BolusType {
    None = 0,
    Normal,
    Extended,
    Combi,
}

impl BolusType {
    /// Every type, in the Kotlin order.
    pub const ALL: [BolusType; 4] = [BolusType::None, BolusType::Normal, BolusType::Extended, BolusType::Combi];

    /// The number on the wire: the position in the Kotlin list.
    #[must_use]
    pub const fn index(self) -> u8 {
        self as u8
    }

    /// Kotlin: `enumValues<BolusType>()[index]`, which throws for 4 and more. Here `None`.
    #[must_use]
    pub fn from_index(index: u8) -> Option<Self> {
        Self::ALL.get(usize::from(index)).copied()
    }
}

/// How the patch tells an alarm. Kotlin: `AlarmSetting`, with its `code`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum AlarmSetting {
    LightVibrateAndBeep = 0,
    LightAndVibrate = 1,
    LightAndBeep = 2,
    LightOnly = 3,
    VibrateAndBeep = 4,
    VibrateOnly = 5,
    BeepOnly = 6,
    None = 7,
}

impl AlarmSetting {
    /// Every setting, in the Kotlin order.
    pub const ALL: [AlarmSetting; 8] = [
        AlarmSetting::LightVibrateAndBeep,
        AlarmSetting::LightAndVibrate,
        AlarmSetting::LightAndBeep,
        AlarmSetting::LightOnly,
        AlarmSetting::VibrateAndBeep,
        AlarmSetting::VibrateOnly,
        AlarmSetting::BeepOnly,
        AlarmSetting::None,
    ];

    /// The byte on the wire. Kotlin: `code`.
    #[must_use]
    pub const fn code(self) -> u8 {
        self as u8
    }
}

/// One alarm of the pump. Kotlin: `AlarmState`. The order is the Kotlin order.
///
/// The alarm field of a status sets and clears the first four entries, by position: bit 0 is
/// [`AlarmState::None`], bit 1 is [`AlarmState::PumpLowBattery`], and so on. The other entries
/// are for a caller that maps a pump state to an alarm.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
#[repr(u8)]
pub enum AlarmState {
    None = 0,
    PumpLowBattery,
    PumpLowReservoir,
    PumpExpiresSoon,
    LowBgSuspended,
    LowBgSuspended2,
    AutoSuspended,
    HourlyMaxSuspended,
    DailyMaxSuspended,
    Suspended,
    Paused,
    Occlusion,
    Expired,
    ReservoirEmpty,
    PatchFault,
    PatchFault2,
    BaseFault,
    BatteryOut,
    NoCalibration,
}

impl AlarmState {
    /// Every alarm, in the Kotlin order.
    pub const ALL: [AlarmState; 19] = [
        AlarmState::None,
        AlarmState::PumpLowBattery,
        AlarmState::PumpLowReservoir,
        AlarmState::PumpExpiresSoon,
        AlarmState::LowBgSuspended,
        AlarmState::LowBgSuspended2,
        AlarmState::AutoSuspended,
        AlarmState::HourlyMaxSuspended,
        AlarmState::DailyMaxSuspended,
        AlarmState::Suspended,
        AlarmState::Paused,
        AlarmState::Occlusion,
        AlarmState::Expired,
        AlarmState::ReservoirEmpty,
        AlarmState::PatchFault,
        AlarmState::PatchFault2,
        AlarmState::BaseFault,
        AlarmState::BatteryOut,
        AlarmState::NoCalibration,
    ];

    /// The position in the Kotlin list.
    #[must_use]
    pub const fn index(self) -> u8 {
        self as u8
    }

    /// Kotlin: `AlarmState.entries[index]`, which throws for 19 and more. Here `None`.
    #[must_use]
    pub fn from_index(index: u8) -> Option<Self> {
        Self::ALL.get(usize::from(index)).copied()
    }
}

/// The alarms that are active: a set of [`AlarmState`], one bit per alarm.
/// Kotlin: `activeAlarms`, a `MutableSet<AlarmState>`.
#[must_use]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct AlarmSet(u32);

impl AlarmSet {
    /// No alarm.
    pub const fn empty() -> Self {
        Self(0)
    }

    /// True when `alarm` is in the set.
    #[must_use]
    pub const fn contains(self, alarm: AlarmState) -> bool {
        self.0 & (1u32 << alarm.index()) != 0
    }

    /// True when no alarm is in the set.
    #[must_use]
    pub const fn is_empty(self) -> bool {
        self.0 == 0
    }

    /// One bit per alarm: bit `n` is the alarm at position `n` of [`AlarmState::ALL`].
    #[must_use]
    pub const fn bits(self) -> u32 {
        self.0
    }

    pub(crate) fn insert(&mut self, alarm: AlarmState) {
        self.0 |= 1u32 << alarm.index();
    }

    pub(crate) fn remove(&mut self, alarm: AlarmState) {
        self.0 &= !(1u32 << alarm.index());
    }
}
