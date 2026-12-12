package com.swaralab.domain.policy

import com.swaralab.domain.model.GearRoute

enum class MonitorPurpose {
    RECORD,
    REVIEW,
}

enum class MonitorDecision {
    ALLOW,
    WARN,
    BLOCK,
}

object MonitorPolicy {
    fun evaluate(output: GearRoute, purpose: MonitorPurpose): MonitorDecision {
        if (purpose == MonitorPurpose.REVIEW) return MonitorDecision.ALLOW
        // Never hard-block a singer: a frozen stage locked people out of playing
        // their own upload. Warn instead and let the recording go ahead.
        return when (output) {
            GearRoute.WIRED, GearRoute.USB -> MonitorDecision.ALLOW
            GearRoute.BLUETOOTH, GearRoute.SPEAKER, GearRoute.BUILTIN_MIC, GearRoute.UNKNOWN -> MonitorDecision.WARN
        }
    }
}
