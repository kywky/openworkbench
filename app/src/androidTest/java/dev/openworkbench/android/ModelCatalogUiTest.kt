package dev.openworkbench.android

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** UI fixtures only; no controller, HTTP or credential vault. */
@RunWith(AndroidJUnit4::class)
class ModelCatalogUiTest {
    @get:Rule val compose = createComposeRule()
    @Before fun plainApplication() {
        assertEquals(Application::class.java, InstrumentationRegistry.getInstrumentation().targetContext.applicationContext.javaClass)
    }
    private val channel = ModelChannel("fixture-channel", "Fixture", "https://fixture.invalid/v1",
        listOf(ModelPreset("manual", "Manual alias", toolsEnabled = true)))
    private val verticalList = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    @Test fun explicitFetchAndSelectedImportDoNotSaveUntilUserClicksSave() {
        var fetched = 0
        val saved = mutableListOf<ModelChannel>()
        compose.setContent {
            OpenWorkbenchTheme(false) {
                ModelsSettingsPanel(listOf(channel), setOf(channel.id), null, false,
                    onSaveChannel = { value, _ -> saved += value }, onDeleteChannel = {}, onSetDefault = {}, onClearChannelKey = {},
                    onFetchModels = { request ->
                        assertEquals(channel.id, request.channelId); assertEquals(channel.baseUrl, request.baseUrl); assertEquals(null, request.newKey)
                        fetched++; ModelCatalogUiResult(listOf("manual", "auto-a", "auto-b"))
                    })
            }
        }
        compose.runOnIdle { assertEquals(0, fetched); assertEquals(emptyList<ModelChannel>(), saved) }
        compose.onNode(verticalList).performScrollToNode(hasText("编辑"))
        compose.onNodeWithText("编辑").performClick()
        compose.runOnIdle { assertEquals(0, fetched) }
        compose.onNodeWithTag("channel-editor-list").performScrollToNode(hasText("拉取模型列表"))
        compose.onNodeWithText("拉取模型列表").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, fetched); assertEquals(emptyList<ModelChannel>(), saved) }
        compose.onNodeWithTag("channel-editor-list").performScrollToNode(hasText("auto-a"))
        compose.onNodeWithTag("catalog-option:manual").assertIsNotEnabled()
        compose.onNodeWithTag("catalog-option:auto-a").assertIsEnabled().performClick()
        compose.onNodeWithTag("channel-editor-list").performScrollToNode(hasText("添加选中模型"))
        compose.onNodeWithText("添加选中模型").performClick()
        compose.runOnIdle { assertEquals(emptyList<ModelChannel>(), saved); assertEquals(1, fetched) }
        compose.onNodeWithText("保存渠道").performClick()
        compose.runOnIdle {
            assertEquals(listOf(channel.copy(models = channel.models + ModelPreset("auto-a", toolsEnabled = false))), saved)
            assertEquals(1, fetched)
        }
    }

    @Test fun fetchFailurePreservesManualModelAndDoesNotRetryAutomatically() {
        var fetched = 0
        val saved = mutableListOf<ModelChannel>()
        val error = "目录读取失败（HTTP 404），可继续手填。"
        compose.setContent {
            OpenWorkbenchTheme(false) {
                ModelsSettingsPanel(listOf(channel), setOf(channel.id), null, false,
                    onSaveChannel = { value, _ -> saved += value }, onDeleteChannel = {}, onSetDefault = {}, onClearChannelKey = {},
                    onFetchModels = { fetched++; ModelCatalogUiResult(error = error) })
            }
        }
        compose.onNode(verticalList).performScrollToNode(hasText("编辑"))
        compose.onNodeWithText("编辑").performClick()
        compose.onNodeWithTag("channel-editor-list").performScrollToNode(hasText("拉取模型列表"))
        compose.onNodeWithText("拉取模型列表").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("channel-editor-list").performScrollToNode(hasText(error))
        compose.onNodeWithText(error).assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, fetched); assertEquals(emptyList<ModelChannel>(), saved) }
        compose.onNodeWithText("保存渠道").performClick()
        compose.runOnIdle { assertEquals(listOf(channel), saved); assertEquals(1, fetched) }
    }
}
