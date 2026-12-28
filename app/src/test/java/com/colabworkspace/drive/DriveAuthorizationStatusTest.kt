package com.colabworkspace.drive

import org.junit.Assert.assertTrue
import org.junit.Test

class DriveAuthorizationStatusTest {
    @Test fun developerErrorShowsRegistration() {
        assertTrue(DriveAuthorizationStatus.message(10, true).contains("SHA-1"))
    }

    @Test fun networkErrorIsNotConsentCancellation() {
        assertTrue(DriveAuthorizationStatus.message(7, true).contains("network"))
    }

    @Test fun missingResultDoesNotAssumeCancellation() {
        assertTrue(DriveAuthorizationStatus.message(null, true).contains("no authorization result"))
    }

    @Test fun internalErrorIsNotMisdiagnosedAsRegistration() {
        val message = DriveAuthorizationStatus.message(8, true)
        assertTrue(message.contains("internal error"))
        assertTrue(!message.contains("registration"))
    }

    @Test fun retryOnlyOnceForInternalRequestFailure() {
        assertTrue(DriveAuthorizationStatus.retryRequest(8, false))
        assertTrue(!DriveAuthorizationStatus.retryRequest(8, true))
        for (code in listOf(10, 16, null)) assertTrue(!DriveAuthorizationStatus.retryRequest(code, false))
    }

    @Test fun unknownStatusIsPreserved() {
        assertTrue(DriveAuthorizationStatus.message(123).contains("123"))
    }
}
