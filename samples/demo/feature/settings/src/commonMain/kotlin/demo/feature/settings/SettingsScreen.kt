package demo.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import demo.feature.settings.res.Res
import demo.feature.settings.res.settings_about_version
import demo.feature.settings.res.settings_language
import demo.feature.settings.res.settings_notifications
import demo.feature.settings.res.settings_onboarding_next
import demo.feature.settings.res.settings_timezone
import demo.feature.settings.res.title
import demo.feature.settings.res.tz_europe_vienna
import org.jetbrains.compose.resources.stringResource

/** Settings: language, notifications and time zone (time zone names come from an ignored file). */
@Composable
fun SettingsScreen(version: String) {
    Column {
        BasicText(stringResource(Res.string.title))
        BasicText(stringResource(Res.string.settings_language))
        BasicText(stringResource(Res.string.settings_notifications))
        BasicText(stringResource(Res.string.settings_timezone) + ": " + stringResource(Res.string.tz_europe_vienna))
        BasicText(stringResource(Res.string.settings_onboarding_next))
        BasicText(stringResource(Res.string.settings_about_version, version))
    }
}
