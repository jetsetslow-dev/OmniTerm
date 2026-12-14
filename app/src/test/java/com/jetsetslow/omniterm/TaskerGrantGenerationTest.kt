package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.automation.taskerGrantApplies
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Tasker edit screen's lookup generation: a result started for one token text may be
 * applied only while that text and generation are still current, so the blurb shown and the
 * token saved can never come from different generations.
 */
class TaskerGrantGenerationTest {

    @Test
    fun aLookupAppliesOnlyWhileItsTokenAndGenerationAreCurrent() {
        assertTrue(taskerGrantApplies("omt_a", "omt_a", generation = 3, currentGeneration = 3))
        assertFalse("the token changed under it", taskerGrantApplies("omt_a", "omt_b", generation = 3, currentGeneration = 3))
        assertFalse("a newer lookup started", taskerGrantApplies("omt_a", "omt_a", generation = 3, currentGeneration = 4))
        assertFalse("both moved on", taskerGrantApplies("omt_a", "omt_b", generation = 3, currentGeneration = 4))
    }
}
