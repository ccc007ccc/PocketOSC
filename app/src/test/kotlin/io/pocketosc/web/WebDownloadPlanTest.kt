package io.pocketosc.web

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDownloadPlanTest {
    private val pending = mapOf("gguf" to 128L, "model" to 3_000_000_000L)
    private fun request(plan: Any) = JSONObject().put("plan", plan)

    @Test fun integerAndLongCountsSurviveTheWire() {
        val reply = request(JSONObject(pending))
        val confirmation = JSONObject(reply.toString())
        assertTrue(confirmation.matchesWebPlan(pending))
        assertTrue(confirmation.matchesWebPlan(pending + ("gguf" to 256L)))
        assertFalse(confirmation.matchesWebPlan(pending + ("model" to 0L)))
        assertFalse(confirmation.matchesWebPlan(pending + ("qnn" to 0L)))
    }

    @Test fun onlyTheExactComponentIdsAndIntegerProgressAreAccepted() {
        assertFalse(JSONObject().matchesWebPlan(pending))
        assertFalse(request(JSONArray()).matchesWebPlan(pending))
        assertFalse(request(JSONObject(pending - "gguf")).matchesWebPlan(pending))
        assertFalse(request(JSONObject(pending - "gguf" + ("other" to 0L))).matchesWebPlan(pending))
        for (value in listOf("128", 128.5, false, -1, JSONObject.NULL)) {
            assertFalse(request(JSONObject(pending).put("gguf", value)).matchesWebPlan(pending))
        }
    }
}
