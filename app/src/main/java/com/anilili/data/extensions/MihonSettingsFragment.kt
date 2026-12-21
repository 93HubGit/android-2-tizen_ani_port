package com.anilili.data.extensions

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.view.ViewGroup
import androidx.preference.*
import cc.anilife.mihon.runtime.MihonSourceBindings
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.preferenceKey
import java.util.Collections
import java.util.IdentityHashMap

/** Standard source preferences use the checked Binder context, never a second preference store. */
class MihonSettingsFragment : PreferenceFragmentCompat() {
    internal var privateContext: Context? = null
    internal var source: ConfigurableSource? = null
    internal var owner: MihonSourceBindings.CallbackScope? = null
    private var preferences: MihonPreferenceScreen? = null
    override fun getContext(): Context? = privateContext ?: super.getContext()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        check(savedInstanceState == null) { "Source preferences require a fresh settings visit" }
        val model = MihonPreferenceScreen(requireNotNull(source), requireNotNull(owner)).also { preferences = it }
        preferenceScreen = model.create(preferenceManager, requireContext())
    }

    // AndroidX exposes this adapter through onCreateAdapter. Bind callbacks can execute source
    // Preference subclasses outside the suspended loader coroutine, so enter the captured visit.
    @SuppressLint("RestrictedApi")
    override fun onCreateAdapter(screen: PreferenceScreen): androidx.recyclerview.widget.RecyclerView.Adapter<*> =
        object : PreferenceGroupAdapter(screen) {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PreferenceViewHolder =
                requireNotNull(owner).call { super.onCreateViewHolder(parent, viewType) }
            override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
                requireNotNull(owner).call { getItem(position)?.let { preferences?.wrap(it) }; super.onBindViewHolder(holder, position) }
            }
        }

    override fun onDestroyView() {
        val binding = owner
        if (binding == null) super.onDestroyView() else binding.call { super.onDestroyView() }
    }
    override fun onDisplayPreferenceDialog(preference: Preference) {
        requireNotNull(owner).call {
            super.onDisplayPreferenceDialog(preference)
            // Bind-edit callbacks are package-private in AndroidX1.2.1. Let AndroidX invoke
            // them intact while this exact visit is bound, rather than reflect or replace them.
            parentFragmentManager.executePendingTransactions()
        }
    }
    override fun onDetach() {
        try { super.onDetach() } finally { source = null; privateContext = null; owner = null; preferences = null }
    }
}

/** Same AndroidX screen builder for the real fragment and the private-owner contract fixtures. */
internal class MihonPreferenceScreen(private val source: ConfigurableSource, private val owner: MihonSourceBindings.CallbackScope) {
    private val wrapped = Collections.newSetFromMap(IdentityHashMap<Preference, Boolean>())
    fun create(manager: PreferenceManager, context: Context): PreferenceScreen = owner.call {
        manager.sharedPreferencesName = source.preferenceKey(); manager.sharedPreferencesMode = Context.MODE_PRIVATE
        manager.createPreferenceScreen(context).also { source.setupPreferenceScreen(it); wrap(it) }
    }
    @SuppressLint("RestrictedApi")
    fun wrap(preference: Preference) {
        if (wrapped.add(preference)) {
            require(wrapped.size <= 2000) { "Source preferences exceed the screen limit" }
            preference.onPreferenceChangeListener?.let { callback ->
                preference.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { item, value -> owner.call { callback.onPreferenceChange(item, value) } }
            }
            preference.onPreferenceClickListener?.let { callback ->
                preference.onPreferenceClickListener = Preference.OnPreferenceClickListener { item -> owner.call { callback.onPreferenceClick(item) } }
            }
            @Suppress("UNCHECKED_CAST")
            (preference.summaryProvider as? Preference.SummaryProvider<Preference>)?.let { summary ->
                preference.summaryProvider = Preference.SummaryProvider<Preference> { item -> owner.call { summary.provideSummary(item) } }
            }
        }
        if (preference is PreferenceGroup) for (index in 0 until preference.preferenceCount) wrap(preference.getPreference(index))
    }
}
