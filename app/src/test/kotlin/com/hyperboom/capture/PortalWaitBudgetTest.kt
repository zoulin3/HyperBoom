package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class PortalWaitBudgetTest {
    @Test fun noRootTimeLeavesExistingBoundedWait() { assertEquals(650L,PortalWaitBudget.remaining(100,100)) }
    @Test fun rootValidationUsesTheNativeCallbackTimeAlreadyElapsed() { assertEquals(250L,PortalWaitBudget.remaining(100,500)) }
    @Test fun slowRootDoesNotAddAnother650ms() { assertEquals(0L,PortalWaitBudget.remaining(100,900)) }
    @Test fun exactDeadlineHasNoRemainingWait() { assertEquals(0L,PortalWaitBudget.remaining(100,750)) }
    @Test fun clockAnomalyDoesNotGrowMaximumWait() { assertEquals(650L,PortalWaitBudget.remaining(500,100)) }
    @Test fun negativeMaximumIsNotAWait() { assertEquals(0L,PortalWaitBudget.remaining(1,2,-1)) }
    @Test fun customBudgetHasBoundedRemainder() { assertEquals(150L,PortalWaitBudget.remaining(100,150,200)) }
}
