package io.wutz.apollo.data.model

/**
 * Representation of a single task/todo item in the agent's plan.
 */
data class TodoItem(
    val id: String,
    val content: String,
    val status: String = "pending", // "pending" | "in_progress" | "completed" | "cancelled"
    val parent: String? = null,
) {
    val isCompleted: Boolean get() = status == "completed" || status == "done"
    val isInProgress: Boolean get() = status == "in_progress" || status == "running"
    val isCancelled: Boolean get() = status == "cancelled" || status == "failed"
    val isSubtask: Boolean get() = !parent.isNullOrBlank()
}

@Suppress("UNCHECKED_CAST")
fun extractTodosFromMap(data: Map<String, Any?>?): List<TodoItem>? {
    if (data == null) return null
    val rawList =
        (data["todos"] as? List<*>)
            // The result is the full list; the arguments of a merge call hold only the changed items.
            ?: ((data["result"] as? Map<String, Any?>)?.get("todos") as? List<*>)
            ?: ((data["args"] as? Map<String, Any?>)?.get("todos") as? List<*>)
            ?: ((data["parameters"] as? Map<String, Any?>)?.get("todos") as? List<*>)
            ?: return null

    // An explicit empty list clears the plan; a non-empty list without any valid item is ignored.
    if (rawList.isEmpty()) return emptyList()
    val items = mutableListOf<TodoItem>()
    for (elem in rawList) {
        val map = elem as? Map<String, Any?> ?: continue
        val id = (map["id"] as? String) ?: continue
        val content = (map["content"] as? String) ?: (map["text"] as? String) ?: ""
        val status = (map["status"] as? String) ?: "pending"
        val parent = (map["parent"] as? String)?.takeIf { it.isNotBlank() }
        items.add(TodoItem(id = id, content = content, status = status, parent = parent))
    }
    return items.takeIf { it.isNotEmpty() }
}
