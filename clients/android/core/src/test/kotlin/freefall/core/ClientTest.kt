package freefall.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ClientTest {
    @Test fun clientName() = assertEquals("freefall-android/0.1", CLIENT_NAME)
}
