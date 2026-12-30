package io.confluent.intellijplugin.ccloud.ui

import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.SimpleListCellRenderer
import io.confluent.intellijplugin.ccloud.auth.CCloudAuthService
import io.confluent.intellijplugin.ccloud.model.Organization
import javax.swing.DefaultComboBoxModel

/**
 * Lists the organizations the signed-in user belongs to and switches the session to the chosen one.
 * Used by both the Settings dialog and the tool window tab. The owner calls [refresh] on
 * [CCloudAuthService.AuthStateListener.onOrganizationsUpdated].
 */
class CCloudOrganizationComboBox : ComboBox<Organization>() {

    /** Whether the user has more than one organization to choose from. */
    val hasChoice: Boolean get() = itemCount > 1

    init {
        renderer = SimpleListCellRenderer.create("") { it.displayName }
        refresh()
        addActionListener {
            val selected = selectedItem as? Organization ?: return@addActionListener
            if (selected.id == CCloudAuthService.getInstance().getOrganizationId()) return@addActionListener
            // Until the switch ends and the owner refreshes
            isEnabled = false
            CCloudAuthService.getInstance().switchOrganization(selected)
        }
    }

    /** Show the current organizations and selection. Replaces the model, so it doesn't count as a user choice. */
    fun refresh() {
        val authService = CCloudAuthService.getInstance()
        val organizations = authService.getOrganizations()
        model = DefaultComboBoxModel(organizations.toTypedArray()).apply {
            selectedItem = organizations.find { it.id == authService.getOrganizationId() }
        }
        isEnabled = true
    }
}
