package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class PortalRecoveryPolicyTest {
    private val pkg=PortalRoutingPolicy.WECHAT
    private fun miss(p:PortalRecoveryPolicy,run:Long,at:Long=run*1_000L,source:String=pkg)=
        p.observe(source,run,at,false,false,false,"no_text")
    @Test fun firstMissDoesNotRefresh() { assertFalse(miss(PortalRecoveryPolicy(),1)) }
    @Test fun twoIndependentMissesRequestOneRefresh() { val p=PortalRecoveryPolicy();assertFalse(miss(p,1));assertTrue(miss(p,2)) }
    @Test fun sameRunIsNeverCountedTwice() { val p=PortalRecoveryPolicy();miss(p,1);assertFalse(miss(p,1));assertTrue(miss(p,2)) }
    @Test fun staleRunCannotRequestRecovery() { val p=PortalRecoveryPolicy();miss(p,4);assertFalse(miss(p,3));assertTrue(miss(p,5)) }
    @Test fun validRootHitNeedsNeitherNativeWaitNorRefresh() { val p=PortalRecoveryPolicy();miss(p,1);assertFalse(p.observe(pkg,2,2000,false,true,false,null));assertFalse(miss(p,3)) }
    @Test fun nativeSignalResetsFailures() { val p=PortalRecoveryPolicy();miss(p,1);assertFalse(p.observe(pkg,2,2000,true,false,false,null));assertFalse(miss(p,3)) }
    @Test fun picturesAreNeverTreatedAsFailedNativeText() { val p=PortalRecoveryPolicy();miss(p,1);assertFalse(p.observe(pkg,2,2000,false,false,true,"no_text"));assertFalse(miss(p,3)) }
    @Test fun passwordKeyboardAndBlockedAppsNeverTriggerRefresh() {
        for(reason in listOf("excluded_password","excluded_input_method","excluded_hold_control","excluded_app","excluded_system_ui")) {
            val p=PortalRecoveryPolicy();miss(p,1);assertFalse(p.observe(pkg,2,2000,false,false,false,reason));assertFalse(miss(p,3))
        }
    }
    @Test fun brokenRootSessionIsNotDiagnosedAsNativeFailure() { val p=PortalRecoveryPolicy();miss(p,1);assertFalse(p.observe(pkg,2,2000,false,false,false,"session_unavailable"));assertFalse(miss(p,3)) }
    @Test fun cooldownPreventsRepeatedRepairOnBlankPage() { val p=PortalRecoveryPolicy();miss(p,1);miss(p,2);for(run in 3L..20L)assertFalse(miss(p,run)) }
    @Test fun onlyTwoRefreshesAllowedWithoutAnyNativeSuccess() {
        val p=PortalRecoveryPolicy();miss(p,1);assertTrue(miss(p,2));miss(p,3,50000);assertTrue(miss(p,4,51000));
        for(run in 5L..20L)assertFalse(miss(p,run,run*100000))
    }
    @Test fun newNativeSuccessAllowsLaterRecoveryButKeepsCooldown() {
        val p=PortalRecoveryPolicy();miss(p,1);miss(p,2);p.observe(pkg,3,3000,true,false,false,null)
        assertFalse(miss(p,4));assertFalse(miss(p,5));assertTrue(miss(p,6,50000))
    }
    @Test fun qqStateIsIndependentAndOrdinaryAppsCannotRefresh() {
        val p=PortalRecoveryPolicy();miss(p,1);assertFalse(miss(p,2,source=PortalRoutingPolicy.QQ));assertTrue(miss(p,3))
        assertFalse(miss(p,4,source="ordinary.reader"))
    }
    @Test fun trustedFreshSharedIdentityIsAccepted() { assertTrue(PortalRecoveryPolicy.authorized(10372,10372,pkg,1000,1200)) }
    @Test fun maliciousUnknownOrWrongUidIsRejected() { for(uid in listOf(-1,0,2000,10373))assertFalse(PortalRecoveryPolicy.authorized(uid,10372,pkg,1000,1200)) }
    @Test fun unsharedIdentityCannotBeReplacedByAMagicString() { assertFalse(PortalRecoveryPolicy.authorized(-1,10372,pkg,1000,1200)) }
    @Test fun expiredFutureAndZeroTimestampRequestsAreRejected() {
        for(pair in listOf(1000L to 5000L,2000L to 1000L,0L to 1000L))assertFalse(PortalRecoveryPolicy.authorized(10372,10372,pkg,pair.first,pair.second))
    }
    @Test fun recoverySourceIsLimitedToWechatAndQq() { assertFalse(PortalRecoveryPolicy.authorized(10372,10372,"other.app",1000,1200)) }
}
