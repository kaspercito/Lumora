package com.lagradost.cloudstream3.ui.account

import android.annotation.SuppressLint
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.edit
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.CommonActivity.loadThemes
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.BiometricAuthenticator
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.BiometricCallback
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.biometricPrompt
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.deviceHasPasswordPinLock
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.promptInfo
import com.lagradost.cloudstream3.utils.BiometricAuthenticator.startBiometricAuthentication
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.Account
import com.lagradost.cloudstream3.utils.UIHelper.enableEdgeToEdgeCompat
import com.lagradost.cloudstream3.utils.UIHelper.openActivity
import com.lagradost.cloudstream3.utils.UIHelper.setNavigationBarColorCompat
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.compose.CloudStreamThemeAppSettings
import com.lagradost.cloudstream4.state.SearchableData
import com.lagradost.cloudstream4.state.sortByInt
import kotlinx.collections.immutable.persistentMapOf

class AccountSelectActivity2 : FragmentActivity(), BiometricCallback {
    companion object {
        var unlocked: Int? = null
        const val IS_FROM_MAIN_ACTIVITY = "isFromMainActivity"
        const val IS_EDITING_FROM_MAIN_ACTIVITY = "isEditingFromMainActivity"
        /** Lumora: se guarda cuando la persona ya configuró su perfil la primera vez */
        const val LUMORA_FIRST_RUN_DONE_KEY = "lumora_first_run_done_v1"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Are we editing and coming from MainActivity?
        val isEditingFromMainActivity = intent.getBooleanExtra(IS_EDITING_FROM_MAIN_ACTIVITY, false)

        // Are we invoked from the main activity to edit it?
        val isFromMainActivity = intent.getBooleanExtra(IS_FROM_MAIN_ACTIVITY, false)

        // Present profiles before the first login.
        val isFirstRun = !isEditingFromMainActivity && !isFromMainActivity &&
            !PreferenceManager.getDefaultSharedPreferences(this)
                .getBoolean(LUMORA_FIRST_RUN_DONE_KEY, false)

        /**
         * Here we set the themes, this *can* be deferred for faster instant login,
         * but has some consequences that makes it undesirable even if it is slower
         *
         * CommonActivity.init : loads the correct locale for default_account
         * loadThemes : loads the correct color on the toast when logging in
         * */
        CommonActivity.init(this)
        loadThemes(this)
        enableEdgeToEdgeCompat()
        setNavigationBarColorCompat(R.attr.primaryBlackBackground)

        /**
         * To avoid touching the UI layer, we use the raw state before the viewmodel is created
         * to enable us to skip account selection but still use the ergonomics of AccountState
         * */
        val profiles = DataStoreHelper.accounts
        if (profiles.any { it.lockPin?.let(ProfilePin::valid) == true }) {
            lifecycleScope.launch {
                val upgraded = withContext(Dispatchers.Default) {
                    profiles.map { account ->
                        val old = account.lockPin
                        if (old != null && ProfilePin.valid(old)) account.copy(lockPin = ProfilePin.encode(old)) else account
                    }.toTypedArray()
                }
                if (DataStoreHelper.accounts.contentEquals(profiles)) DataStoreHelper.accounts = upgraded
                recreate()
            }
            return
        }
        val defaultName = getString(R.string.default_account)
        val defaultAccount = Account(
            keyIndex = 0,
            name = defaultName,
            defaultImageIndex = 0,
        )
        val initialState = AccountState(
            canEditAccount = isEditingFromMainActivity,
            lastLoginKeyIndex = DataStoreHelper.selectedKeyIndex,
            accounts = SearchableData.from(
                /** We must always have a default account
                 * even if DataStoreHelper.accounts.size = 0 */
                data = persistentMapOf(defaultAccount.keyIndex to defaultAccount)
                    .puttingAll(DataStoreHelper.accounts.associateBy { it.keyIndex }),
                sortedBy = sortByInt { it.keyIndex }
            )
        )

        val settings = AppSettings(this)
        val skipAccountSelection = settings.security.skipAccountSelection.get() && initialState.accounts.data.values.none { it.lockPin != null }

        // Only bypass the picker when explicitly requested and no profile is locked.
        if (
            !isFromMainActivity &&
            !isEditingFromMainActivity &&
            !isFirstRun &&
            skipAccountSelection
        ) {
            /** We must have an account without a pin */
            val currentAccount = initialState.accounts.data[initialState.lastLoginKeyIndex]
            if (
                currentAccount != null &&
                currentAccount.lockPin == null
            ) {
                /**
                 * Show toast if we have many accounts,
                 * as it is unnecessary for 1 account
                 * */
                DataStoreHelper.setAccount(
                    currentAccount,
                    showToast = initialState.accounts.data.size > 1
                )
                /**
                 * We avoid using the viewmodel Login as we
                 * can return *before* we load Compose code!
                 * */
                navigateToMainActivity()
                return
            }
        }

        /**
         * If this app is locked with biometrics,
         * then require that on a startup that is not skipped!
         * */
        if (
            !isFromMainActivity &&
            !isEditingFromMainActivity &&
            isLayout(PHONE) &&
            settings.security.biometrics.get() &&
            deviceHasPasswordPinLock(this)
        ) {
            startBiometricAuthentication(
                this,
                R.string.biometric_authentication_title,
                false
            )
            promptInfo?.let { prompt ->
                biometricPrompt?.authenticate(prompt)
            }
        }

        setContent {
            val viewModel = viewModel<AccountViewModel2> {
                AccountViewModel2(
                    defaultAccount = defaultAccount,
                    initialState = initialState
                )
            }
            val state by viewModel.state.collectAsState()
            if (state.loggedInWith != null) {
                androidx.compose.runtime.LaunchedEffect(state.loggedInWith) { navigateToMainActivity() }
            }
            CloudStreamThemeAppSettings {
                AccountScreen.Content(state, viewModel::onAction)
            }
        }
    }

    @SuppressLint("UnsafeIntentLaunch")
    private fun navigateToMainActivity() {
        unlocked = DataStoreHelper.selectedKeyIndex
        PreferenceManager.getDefaultSharedPreferences(this).edit {
            putBoolean(LUMORA_FIRST_RUN_DONE_KEY, true)
        }
        // We want to propagate any intent we get here to MainActivity since this is just an intermediary
        val next = android.content.Intent(intent).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        openActivity(MainActivity::class.java, baseIntent = next)
        finish() // Finish the account selection activity
    }

    override fun onAuthenticationSuccess() {
        Log.i(BiometricAuthenticator.TAG, "Authentication successful in AccountSelectActivity")
    }

    override fun onAuthenticationError() {
        finish()
    }
}