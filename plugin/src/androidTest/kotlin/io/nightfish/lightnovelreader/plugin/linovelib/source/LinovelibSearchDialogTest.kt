package io.nightfish.lightnovelreader.plugin.linovelib.source

import android.os.Build
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinovelibSearchDialogTest {
    @Test
    fun captchaIsPlainTextWithoutPasswordHints() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val input = createSearchCodeInput(instrumentation.targetContext)
            val editor = EditorInfo()
            input.onCreateInputConnection(editor)
            val mask = InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION
            assertEquals(InputType.TYPE_CLASS_TEXT, input.inputType and mask)
            assertEquals(InputType.TYPE_CLASS_TEXT, editor.inputType and mask)
            assertFalse(input.isSaveEnabled)
            if (Build.VERSION.SDK_INT >= 26) {
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, input.importantForAutofill)
                assertTrue(input.autofillHints.isNullOrEmpty())
                assertTrue(editor.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
            }
        }
    }
}
