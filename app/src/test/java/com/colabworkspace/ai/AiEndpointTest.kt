package com.colabworkspace.ai

import org.junit.Assert.*
import org.junit.Test

class AiEndpointTest {
    @Test fun acceptsHttpsAndLoopback() {
        assertEquals("https://model.example/v1/chat/completions", AiEndpoint.completionUrl("https://model.example/v1/"))
        assertEquals("http://127.0.0.1:8080/v1/chat/completions", AiEndpoint.completionUrl("http://127.0.0.1:8080/v1"))
        assertEquals("https://model.example/chat/completions", AiEndpoint.completionUrl("https://model.example/chat/completions"))
    }

    @Test fun rejectsUnsafeOrInvalidEndpoints() {
        listOf("", "http://192.168.1.3:8080/v1", "http://127.0.0.1.example/v1", "file:///tmp/a",
            "https://user:secret@model.example/v1", "https://model.example/v1?token=123",
            "https://model.example/v1#secret", "https://model.example:99999/v1", "https://model.example/../v1")
            .forEach { assertNull(it, AiEndpoint.completionUrl(it)) }
    }
}
