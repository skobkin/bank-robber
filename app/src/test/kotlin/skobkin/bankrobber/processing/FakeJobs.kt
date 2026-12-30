package skobkin.bankrobber.processing

internal class FakeJobs : JobPlatform {
    var listed = false
    var result = true
    var failure: Exception? = null
    var scheduled = 0

    override fun pending(): Boolean {
        failure?.let { throw it }
        return listed
    }

    override fun schedule(): Boolean {
        failure?.let { throw it }
        scheduled++
        if (result) listed = true
        return result
    }
}
