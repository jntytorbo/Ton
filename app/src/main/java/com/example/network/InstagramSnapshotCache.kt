package com.example.network

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lightweight local disk snapshot for stale-while-revalidate Instagram rendering.
 * Stores up to 20 feed posts, 20 saved posts, and 30 story tray headers in app cache
 * (cleared on sign-out, account switch, or after [InstagramClient.CACHE_TTL_MS]).
 */
internal object InstagramSnapshotCache {
    private const val FILE_NAME = "instagram_ui_snapshot_v1.json"
    private const val MAX_POSTS = 20
    private const val MAX_STORIES = 30

    data class SnapshotData(
        val dsUserId: String,
        val savedAtMs: Long,
        val feedPosts: List<InstagramPost> = emptyList(),
        val feedNextMaxId: String? = null,
        val feedMoreAvailable: Boolean = false,
        val storyReels: List<InstagramStoryReel> = emptyList(),
        val savedPosts: List<InstagramPost> = emptyList(),
        val savedNextMaxId: String? = null,
        val savedMoreAvailable: Boolean = false
    )

    private fun snapshotFile(context: Context): File = File(context.applicationContext.cacheDir, FILE_NAME)

    suspend fun load(context: Context, expectedUserId: String): SnapshotData? = withContext(Dispatchers.IO) {
        if (expectedUserId.isBlank()) return@withContext null
        runCatching {
            val file = snapshotFile(context)
            if (!file.exists() || file.length() <= 2L) return@withContext null
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val userId = obj.optString("dsUserId")
            val savedAt = obj.optLong("savedAtMs", 0L)
            if (userId != expectedUserId || savedAt <= 0L || (System.currentTimeMillis() - savedAt) >= InstagramClient.CACHE_TTL_MS) {
                return@withContext null
            }
            val feedPosts = decodePosts(obj.optJSONArray("feedPosts"))
            val storyReels = decodeStoryReels(obj.optJSONArray("storyReels"))
            val savedPosts = decodePosts(obj.optJSONArray("savedPosts"))
            if (feedPosts.isEmpty() && storyReels.isEmpty() && savedPosts.isEmpty()) {
                return@withContext null
            }
            SnapshotData(
                dsUserId = userId,
                savedAtMs = savedAt,
                feedPosts = feedPosts,
                feedNextMaxId = obj.optString("feedNextMaxId").takeIf { it.isNotBlank() && it != "null" },
                feedMoreAvailable = obj.optBoolean("feedMoreAvailable", false),
                storyReels = storyReels,
                savedPosts = savedPosts,
                savedNextMaxId = obj.optString("savedNextMaxId").takeIf { it.isNotBlank() && it != "null" },
                savedMoreAvailable = obj.optBoolean("savedMoreAvailable", false)
            )
        }.getOrNull()
    }

    suspend fun save(context: Context, data: SnapshotData) = withContext(Dispatchers.IO) {
        if (data.dsUserId.isBlank()) return@withContext
        runCatching {
            val root = JSONObject().apply {
                put("dsUserId", data.dsUserId)
                put("savedAtMs", data.savedAtMs)
                put("feedPosts", encodePosts(data.feedPosts.take(MAX_POSTS)))
                put("feedNextMaxId", data.feedNextMaxId ?: JSONObject.NULL)
                put("feedMoreAvailable", data.feedMoreAvailable)
                put("storyReels", encodeStoryReels(data.storyReels.take(MAX_STORIES)))
                put("savedPosts", encodePosts(data.savedPosts.take(MAX_POSTS)))
                put("savedNextMaxId", data.savedNextMaxId ?: JSONObject.NULL)
                put("savedMoreAvailable", data.savedMoreAvailable)
            }
            val target = snapshotFile(context)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun clear(context: Context) {
        runCatching {
            val target = snapshotFile(context)
            if (target.exists()) target.delete()
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun encodeUser(u: InstagramUser): JSONObject = JSONObject().apply {
        put("id", u.id)
        put("username", u.username)
        put("fullName", u.fullName)
        put("profilePicUrl", u.profilePicUrl)
        put("isVerified", u.isVerified)
        put("isPrivate", u.isPrivate)
        put("biography", u.biography)
        put("externalUrl", u.externalUrl)
        put("postCount", u.postCount)
        put("followerCount", u.followerCount)
        put("followingCount", u.followingCount)
        put("hasActiveStory", u.hasActiveStory)
        put("isFollowedByViewer", u.isFollowedByViewer)
        put("countsKnown", u.countsKnown)
    }

    private fun decodeUser(obj: JSONObject?): InstagramUser? {
        if (obj == null) return null
        val id = obj.optString("id")
        val username = obj.optString("username")
        if (id.isBlank() && username.isBlank()) return null
        return InstagramUser(
            id = id,
            username = username,
            fullName = obj.optString("fullName"),
            profilePicUrl = obj.optString("profilePicUrl"),
            isVerified = obj.optBoolean("isVerified", false),
            isPrivate = obj.optBoolean("isPrivate", false),
            biography = obj.optString("biography"),
            externalUrl = obj.optString("externalUrl"),
            postCount = obj.optInt("postCount", 0),
            followerCount = obj.optLong("followerCount", 0L),
            followingCount = obj.optLong("followingCount", 0L),
            hasActiveStory = obj.optBoolean("hasActiveStory", false),
            isFollowedByViewer = obj.optBoolean("isFollowedByViewer", false),
            countsKnown = obj.optBoolean("countsKnown", true)
        )
    }

    private fun encodeMediaItem(m: InstagramMediaItem): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("code", m.code)
        put("isVideo", m.isVideo)
        put("imageUrl", m.imageUrl)
        put("thumbUrl", m.thumbUrl)
        put("videoUrl", m.videoUrl)
        put("width", m.width)
        put("height", m.height)
    }

    private fun decodeMediaItem(obj: JSONObject?): InstagramMediaItem? {
        if (obj == null) return null
        val id = obj.optString("id")
        val img = obj.optString("imageUrl")
        val vid = obj.optString("videoUrl")
        if (id.isBlank() && img.isBlank() && vid.isBlank()) return null
        return InstagramMediaItem(
            id = id,
            code = obj.optString("code"),
            isVideo = obj.optBoolean("isVideo", false),
            imageUrl = img,
            thumbUrl = obj.optString("thumbUrl"),
            videoUrl = vid,
            dashManifest = obj.optString("dashManifest"),
            width = obj.optInt("width", 1).coerceAtLeast(1),
            height = obj.optInt("height", 1).coerceAtLeast(1)
        )
    }

    private fun encodePosts(posts: List<InstagramPost>): JSONArray {
        val arr = JSONArray()
        for (p in posts) {
            val mediaArr = JSONArray()
            p.mediaItems.forEach { mediaArr.put(encodeMediaItem(it)) }
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("code", p.code)
                    put("owner", encodeUser(p.owner))
                    put("caption", p.caption)
                    put("takenAtSeconds", p.takenAtSeconds)
                    put("likeCount", p.likeCount)
                    put("commentCount", p.commentCount)
                    put("shareCount", p.shareCount)
                    put("mediaItems", mediaArr)
                    put("hasLiked", p.hasLiked)
                    put("hasSaved", p.hasSaved)
                    put("productType", p.productType)
                    put("likeCountDisabled", p.likeCountDisabled)
                }
            )
        }
        return arr
    }

    private fun decodePosts(arr: JSONArray?): List<InstagramPost> {
        if (arr == null) return emptyList()
        val out = ArrayList<InstagramPost>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val owner = decodeUser(obj.optJSONObject("owner")) ?: continue
            val mediaArr = obj.optJSONArray("mediaItems")
            val media = mutableListOf<InstagramMediaItem>()
            if (mediaArr != null) {
                for (j in 0 until mediaArr.length()) {
                    decodeMediaItem(mediaArr.optJSONObject(j))?.let(media::add)
                }
            }
            val id = obj.optString("id")
            if (id.isBlank() || media.isEmpty()) continue
            out.add(
                InstagramPost(
                    id = id,
                    code = obj.optString("code"),
                    owner = owner,
                    caption = obj.optString("caption"),
                    takenAtSeconds = obj.optLong("takenAtSeconds", 0L),
                    likeCount = obj.optLong("likeCount", 0L),
                    commentCount = obj.optLong("commentCount", 0L),
                    shareCount = obj.optLong("shareCount", 0L),
                    mediaItems = media,
                    hasLiked = obj.optBoolean("hasLiked", false),
                    hasSaved = obj.optBoolean("hasSaved", false),
                    productType = obj.optString("productType"),
                    likeCountDisabled = obj.optBoolean("likeCountDisabled", false)
                )
            )
        }
        return out
    }

    private fun encodeStoryReels(reels: List<InstagramStoryReel>): JSONArray {
        val arr = JSONArray()
        for (r in reels) {
            arr.put(
                JSONObject().apply {
                    put("user", encodeUser(r.user))
                    put("latestReelMedia", r.latestReelMedia)
                    put("seen", r.seen)
                }
            )
        }
        return arr
    }

    private fun decodeStoryReels(arr: JSONArray?): List<InstagramStoryReel> {
        if (arr == null) return emptyList()
        val out = ArrayList<InstagramStoryReel>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val user = decodeUser(obj.optJSONObject("user")) ?: continue
            out.add(
                InstagramStoryReel(
                    user = user,
                    latestReelMedia = obj.optLong("latestReelMedia", 0L),
                    seen = obj.optLong("seen", 0L)
                )
            )
        }
        return out
    }
}
