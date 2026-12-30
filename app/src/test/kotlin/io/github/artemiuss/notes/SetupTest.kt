package io.github.artemiuss.notes

import androidx.test.core.app.ActivityScenario
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = App::class)
class SetupTest {
    @Test
    fun `the activity starts`() {
        ActivityScenario.launch(MainActivity::class.java).close()
    }
}
