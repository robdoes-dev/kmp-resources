package demo.android

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

/** Plain Android module: resources come from res/values and are used via R.string. */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = getString(R.string.welcome_message, "Ada") })
        title = getString(R.string.app_name)
    }
}
