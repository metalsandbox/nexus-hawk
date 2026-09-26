package com.example.nexushawk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetentionPolicyTest {
    @Test fun deletesWhenCapacityExceeded() = assertTrue(RetentionPolicy.shouldDelete(101, 100, 100, 10))
    @Test fun deletesWhenFreeSpaceIsLow() = assertTrue(RetentionPolicy.shouldDelete(10, 9, 100, 10))
    @Test fun preservesMediaWithinCapacity() = assertFalse(RetentionPolicy.shouldDelete(100, 10, 100, 10))
}
