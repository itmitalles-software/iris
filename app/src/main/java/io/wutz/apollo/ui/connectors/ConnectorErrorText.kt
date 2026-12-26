package io.wutz.apollo.ui.connectors

import androidx.annotation.StringRes
import io.wutz.apollo.R
import io.wutz.apollo.data.model.ConnectorError

/** The text in the app language; [ConnectorError.message] is English and meant for logs and tests. */
@StringRes
internal fun ConnectorError.messageRes(): Int =
    when (this) {
        is ConnectorError.InvalidParams -> R.string.session_integrations_err_invalid_params

        is ConnectorError.NotOwner -> R.string.session_integrations_err_not_owner

        is ConnectorError.Unavailable -> R.string.session_integrations_err_unavailable

        is ConnectorError.UnsupportedRuntime -> R.string.session_integrations_err_unsupported_runtime

        is ConnectorError.UnsupportedBackend -> R.string.session_integrations_err_unsupported_backend

        is ConnectorError.RequestFailed -> R.string.session_integrations_err_request_failed

        is ConnectorError.InvalidResponse,
        is ConnectorError.MalformedEnvelope,
        -> R.string.session_integrations_err_invalid_response

        is ConnectorError.NetworkError -> R.string.session_integrations_err_network

        is ConnectorError.AliasTaken -> R.string.account_connectors_alias_taken

        is ConnectorError.Other -> R.string.session_integrations_err_generic
    }
