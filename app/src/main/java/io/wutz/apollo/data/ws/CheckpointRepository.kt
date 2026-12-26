package io.wutz.apollo.data.ws

import io.wutz.apollo.data.ws.contract.RollbackDiffParams
import io.wutz.apollo.data.ws.contract.RollbackDiffResult
import io.wutz.apollo.data.ws.contract.RollbackListParams
import io.wutz.apollo.data.ws.contract.RollbackListResult
import io.wutz.apollo.data.ws.contract.RollbackRestoreParams
import io.wutz.apollo.data.ws.contract.RollbackRestoreResult
import io.wutz.apollo.data.ws.contract.RpcMethod
import io.wutz.apollo.data.ws.contract.RpcMethods
import io.wutz.apollo.data.ws.contract.TypedRpcCaller
import kotlinx.coroutines.CancellationException

/** Outcome of one checkpoint RPC; failures never reach the shared chat error banner. */
sealed interface CheckpointResult<out T> {
    data class Success<T>(
        val value: T,
    ) : CheckpointResult<T>

    /** The gateway does not know the `rollback.*` methods (JSON-RPC `-32601`): the entry is hidden. */
    data object Unsupported : CheckpointResult<Nothing>

    /** The gateway refused: [code] is its JSON-RPC code (0 when none), [message] its English text. */
    data class Failure(
        val code: Int,
        val message: String,
    ) : CheckpointResult<Nothing>
}

/** Gateway code for "this action would rewrite the history while a turn is running". */
const val CHECKPOINT_ERR_BUSY = 4009

/** Gateway code for "session not found" (the live session is gone, e.g. after a server restart). */
const val CHECKPOINT_ERR_NO_SESSION = 4001

/** JSON-RPC "method not found". */
const val RPC_METHOD_NOT_FOUND = -32601

/**
 * Per-session checkpoint rollback over `rollback.list`, `rollback.diff` and `rollback.restore` (issue #36).
 * All three act on the live session's working directory, so they take the runtime session id.
 */
interface CheckpointRepository {
    suspend fun list(sessionId: String): CheckpointResult<RollbackListResult>

    suspend fun diff(
        sessionId: String,
        hash: String,
    ): CheckpointResult<RollbackDiffResult>

    /** Restore everything ([filePath] null) or only [filePath] (relative to the session directory). */
    suspend fun restore(
        sessionId: String,
        hash: String,
        filePath: String? = null,
    ): CheckpointResult<RollbackRestoreResult>

    companion object : CheckpointRepository by HermesCheckpointRepository()
}

// The sheet renders failures itself, so the gateway's generic error event is suppressed.
private object CheckpointRpcCaller : TypedRpcCaller {
    override suspend fun <P, R> call(
        method: RpcMethod<P, R>,
        params: P,
    ): R = HermesWsClient.call(method, params, suppressErrorEvent = true)
}

class HermesCheckpointRepository(
    private val caller: TypedRpcCaller = CheckpointRpcCaller,
) : CheckpointRepository {
    private suspend fun <T> guarded(block: suspend () -> T): CheckpointResult<T> =
        try {
            CheckpointResult.Success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: HermesWsClient.HermesRpcException) {
            if (e.code == RPC_METHOD_NOT_FOUND) {
                CheckpointResult.Unsupported
            } else {
                CheckpointResult.Failure(e.code, e.message.orEmpty())
            }
        } catch (e: kotlinx.serialization.SerializationException) {
            CheckpointResult.Failure(0, "Unexpected gateway response: ${e.message.orEmpty()}")
        } catch (e: Exception) {
            CheckpointResult.Failure(0, e.message.orEmpty())
        }

    override suspend fun list(sessionId: String): CheckpointResult<RollbackListResult> =
        guarded { caller.call(RpcMethods.ROLLBACK_LIST, RollbackListParams(sessionId)) }

    override suspend fun diff(
        sessionId: String,
        hash: String,
    ): CheckpointResult<RollbackDiffResult> =
        guarded { caller.call(RpcMethods.ROLLBACK_DIFF, RollbackDiffParams(sessionId, hash)) }

    override suspend fun restore(
        sessionId: String,
        hash: String,
        filePath: String?,
    ): CheckpointResult<RollbackRestoreResult> =
        guarded {
            val params = RollbackRestoreParams(sessionId, hash, filePath?.takeIf { it.isNotBlank() })
            caller.call(RpcMethods.ROLLBACK_RESTORE, params)
        }
}
