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

    @Test fun unknownStatusIsPreserved() {
        assertTrue(DriveAuthorizationStatus.message(123).contains("123"))
    }
}
