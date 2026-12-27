package com.colabworkspace.util

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class UploadMimeTypesTest {
    @Test fun normalizesAcceptTypes() {
        assertArrayEquals(arrayOf("image/*", "text/csv"), UploadMimeTypes.normalize(arrayOf(" image/* ", ".csv", "text/csv")))
    }
    @Test fun handlesCloudProviderAndMissingAccept() {
        assertArrayEquals(arrayOf("*/*"), UploadMimeTypes.normalize(arrayOf(".ipynb")))
        assertArrayEquals(arrayOf("*/*"), UploadMimeTypes.normalize(null))
        assertArrayEquals(arrayOf("*/*"), UploadMimeTypes.normalize(arrayOf("broken")))
    }
}
