/*
 *   Copyright 2019 Jeffrey Liu (scubajeffrey@protonmail.ch)
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package site.leos.apps.lespas.gallery

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.LinearLayoutCompat
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.app.SharedElementCallback
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.Slide
import androidx.transition.TransitionManager
import androidx.viewpager2.widget.ViewPager2
import com.github.chrisbanes.photoview.PhotoView
import com.google.android.material.transition.MaterialContainerTransform
import com.panoramagl.PLManager
import com.panoramagl.PLSphericalPanorama
import kotlinx.coroutines.launch
import site.leos.apps.lespas.R
import site.leos.apps.lespas.helper.MediaSliderTransitionListener
import site.leos.apps.lespas.helper.MetaDataDialogFragment
import site.leos.apps.lespas.helper.SeamlessMediaSliderAdapter
import site.leos.apps.lespas.helper.ShareOutDialogFragment
import site.leos.apps.lespas.helper.Tools
import site.leos.apps.lespas.helper.VideoPlayerViewModel
import site.leos.apps.lespas.helper.VideoPlayerViewModelFactory
import site.leos.apps.lespas.publication.NCShareViewModel
import site.leos.apps.lespas.sync.ActionViewModel
import site.leos.apps.lespas.sync.DestinationDialogFragment
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

class GallerySlideFragment : Fragment() {
    private lateinit var mediaAdapter: MediaSlideAdapter
    private lateinit var mediaViewPager: ViewPager2
    private lateinit var navigationBarBackgound: LinearLayoutCompat
    private lateinit var controlsContainer: ConstraintLayout
    private lateinit var tvPath: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvSize: TextView
    private lateinit var localIndicator: ImageView
    private lateinit var archiveIndicator: ImageView
    private lateinit var removeButton: ImageButton
    private lateinit var useAsButton: ImageButton
    private lateinit var folderArgument: String

    private val actionModel: ActionViewModel by viewModels(ownerProducer = { requireParentFragment() })
    private val imageLoaderModel: NCShareViewModel by activityViewModels()
    private val galleryModel: GalleryFragment.GalleryViewModel by viewModels(ownerProducer = { requireParentFragment() }) { GalleryFragment.GalleryViewModelFactory(requireActivity(), imageLoaderModel, actionModel) }
    private lateinit var playerViewModel: VideoPlayerViewModel

    private lateinit var window: Window

    private var previousOrientationSetting = 0
    private var previousTitleBarDisplayOption = 0
    private var autoRotate = false
    private var nextInLine = ""
    private val handler = Handler(Looper.getMainLooper())
    private val isAndroid15 = Build.VERSION.SDK_INT > Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    private var hdrHeadroom = 5.0f
    private var firstSlide = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        folderArgument = requireArguments().getString(ARGUMENT_FOLDER) ?: ""
        playerViewModel = ViewModelProvider(this, VideoPlayerViewModelFactory(requireActivity(), imageLoaderModel.getCallFactory(), imageLoaderModel.getPlayerCache(), imageLoaderModel.getSessionVolumePercentage()))[VideoPlayerViewModel::class.java]

        mediaAdapter = MediaSlideAdapter(
            requireContext(),
            imageLoaderModel.getResourceRoot(),
            Tools.getDisplayDimension(requireActivity()).first,
            playerViewModel,
            { state -> toggleBottomControls(state) },
            { localMedia, imageView, type ->
                if (type == NCShareViewModel.TYPE_NULL) {
                    startPostponedEnterTransition()
                    firstSlide = false
                }
                else imageLoaderModel.setImagePhoto(localMedia.media, imageView!!, type) { isFullType ->
                    startPostponedEnterTransition()
                    if (firstSlide && isFullType) {
                        mediaViewPager.beginFakeDrag()
                        mediaViewPager.fakeDragBy(0f)
                        mediaViewPager.endFakeDrag()
                        firstSlide = false
                    }
                }
            },
            { localMedia, imageView, plManager, panorama ->
                imageLoaderModel.setImagePhoto(localMedia.media, imageView!!, NCShareViewModel.TYPE_PANORAMA, plManager, panorama) {
                    startPostponedEnterTransition()
                    firstSlide = false
                }
            },
            { view -> imageLoaderModel.cancelSetImagePhoto(view) },
        ).apply { stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT }

        previousOrientationSetting = requireActivity().requestedOrientation
        PreferenceManager.getDefaultSharedPreferences(requireContext()).apply {
            autoRotate = getBoolean(requireContext().getString(R.string.auto_rotate_perf_key), false)
        }

        // Adjusting the shared element mapping
        setEnterSharedElementCallback(object : SharedElementCallback() {
            override fun onMapSharedElements(names: MutableList<String>?, sharedElements: MutableMap<String, View>?) {
                if (names?.isNotEmpty() == true) mediaViewPager.getChildAt(0)?.findViewById<View>(R.id.media)?.run { sharedElements?.put(names[0], this) }
            }
        })

        this.window = requireActivity().window
        playerViewModel.setWindow(window)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) hdrHeadroom = requireContext().display.highestHdrSdrRatio
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        (activity as AppCompatActivity).supportActionBar?.hide()
        Tools.setImmersive(window, true)

        return inflater.inflate(R.layout.fragment_gallery_slide, container, false)
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        postponeEnterTransition()

        tvPath = view.findViewById(R.id.path)
        tvDate = view.findViewById(R.id.date)
        tvSize = view.findViewById(R.id.size)
        localIndicator = view.findViewById(R.id.local)
        archiveIndicator = view.findViewById(R.id.archive)
        mediaViewPager = view.findViewById<ViewPager2>(R.id.pager).apply {
            adapter = mediaAdapter

            // Use reflection to reduce Viewpager2 slide sensitivity, so that PhotoView inside can zoom presently
            val recyclerView = (ViewPager2::class.java.getDeclaredField("mRecyclerView").apply{ isAccessible = true }).get(this) as RecyclerView
            (RecyclerView::class.java.getDeclaredField("mTouchSlop")).apply {
                isAccessible = true
                set(recyclerView, (get(recyclerView) as Int) * 4)
            }

            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageScrollStateChanged(state: Int) {
                    super.onPageScrollStateChanged(state)
                    when(state) {
                        ViewPager2.SCROLL_STATE_SETTLING -> handler.post(hideBottomControls)
                        ViewPager2.SCROLL_STATE_IDLE -> mediaViewPager.getChildAt(0)?.findViewById<View>(R.id.media)?.apply {
                            if (this is PhotoView) {
                                if (getTag(R.id.HDR_TAG) as Boolean? == true) {
                                    window.colorMode = ActivityInfo.COLOR_MODE_HDR
                                    if (isAndroid15) window.desiredHdrHeadroom = hdrHeadroom
                                }
                                else {
                                    window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT
                                    if (isAndroid15) window.desiredHdrHeadroom = 0f
                                }
                            } else if (isAndroid15) window.desiredHdrHeadroom = 0f
                        }
                    }
                }

                @SuppressLint("SetTextI18n")
                override fun onPageSelected(position: Int) {
                    super.onPageSelected(position)

                    try {
                        mediaAdapter.getGalleryMediaAt(position).run {
                            media.run {
                                if (autoRotate) requireActivity().requestedOrientation = if (this.photo.width > this.photo.height) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                galleryModel.setCurrentPhotoId(photo.id)
                                tvPath.text = "${galleryModel.getFullPath(photo.id)}${photo.name}"
                                tvDate.text = "${photo.lastModified.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())}, ${photo.lastModified.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}"
                                tvSize.text = Tools.humanReadableByteCountSI(photo.caption.toLong()) + if (photo.width > 0) ",  ${photo.width} × ${photo.height}" else ""
                                removeButton.isEnabled = photo.lastModified != LocalDateTime.MAX
                                useAsButton.isEnabled = photo.mimeType.startsWith("image")
                            }
                            localIndicator.isActivated = atLocal()
                            archiveIndicator.isActivated = atRemote()
                        }
                    } catch (_: IndexOutOfBoundsException) {}

                }
            })
        }

        sharedElementEnterTransition = MaterialContainerTransform().apply {
            duration = resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
            scrimColor = Color.TRANSPARENT
            fadeMode = MaterialContainerTransform.FADE_MODE_CROSS
        }.apply { addListener(MediaSliderTransitionListener(mediaViewPager)) }

        // Controls
        controlsContainer = view.findViewById(R.id.bottom_controls_container)
        ViewCompat.setOnApplyWindowInsetsListener(controlsContainer) { v, insets->
            @Suppress("DEPRECATION")
            if (insets.isVisible(WindowInsetsCompat.Type.navigationBars()) || window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION == 0) {
                val systemBar = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                val displayCutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
                v.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    bottomMargin = systemBar.bottom
                    rightMargin = systemBar.right + displayCutout.right
                    leftMargin = systemBar.left + displayCutout.left
                }
            }
            insets
        }

        navigationBarBackgound = view.findViewById(R.id.navigation_bar_background)
        ViewCompat.setOnApplyWindowInsetsListener(navigationBarBackgound) { v, insets ->
            v.isVisible = insets.isVisible(WindowInsetsCompat.Type.navigationBars())
            if (v.isVisible) v.updateLayoutParams<ViewGroup.LayoutParams> { height = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom }
            insets
        }

        view.findViewById<ImageButton>(R.id.info_button).setOnClickListener {
            if (parentFragmentManager.findFragmentByTag(INFO_DIALOG) == null) {
                MetaDataDialogFragment.newInstance(
                    media = mediaAdapter.getPhotoAt(mediaViewPager.currentItem),
                    hasSizeInfo = mediaAdapter.getGalleryMediaAt(mediaViewPager.currentItem).isRemote(),
                    isHDR = window.colorMode == ActivityInfo.COLOR_MODE_HDR
                ).show(parentFragmentManager, INFO_DIALOG)
            }
        }
        removeButton = view.findViewById<ImageButton>(R.id.remove_button).apply {
            if (folderArgument == GalleryFragment.TRASH_FOLDER) {
                setImageDrawable(ContextCompat.getDrawable(requireContext(), R.drawable.ic_baseline_restore_from_trash_24))
                getString(R.string.action_undelete).let { buttonText ->
                    tooltipText = buttonText
                    contentDescription = buttonText
                }
            }
            setOnClickListener {
                mediaAdapter.getPhotoAt(mediaViewPager.currentItem).photo.let { photo ->
                    when {
                        folderArgument == GalleryFragment.TRASH_FOLDER -> galleryModel.restore(listOf(photo.id), nextInLine)
/*
                        Build.VERSION.SDK_INT == Build.VERSION_CODES.R || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !MediaStore.canManageMedia(requireContext())) -> {
                            galleryModel.registerNextInLine(getNextInLine(removeLocalCopyOnly = !defaultSyncDeletionSetting))
                            galleryModel.remove(listOf(photo.id), removeArchive = defaultSyncDeletionSetting)
                        }
*/
                        parentFragmentManager.findFragmentByTag(GalleryDeletionDialogFragment.GALLERY_DELETION_DIALOG_RESULT_KEY) == null -> {
                            val location = mediaAdapter.getGalleryMediaAt(mediaViewPager.currentItem).location
                            GalleryDeletionDialogFragment.newInstance(
                                GALLERY_SLIDE_REQUEST_KEY,
                                location != GalleryFragment.GalleryMedia.IS_REMOTE, true,
                                location != GalleryFragment.GalleryMedia.IS_LOCAL, PreferenceManager.getDefaultSharedPreferences(requireContext()).getBoolean(getString(R.string.sync_deletion_perf_key) , false)
                            ).show(parentFragmentManager, GalleryDeletionDialogFragment.GALLERY_DELETION_DIALOG_RESULT_KEY)
                        }
                    }
                }
            }
        }
        useAsButton = view.findViewById<ImageButton>(R.id.use_as_button).apply {
            setOnClickListener { galleryModel.shareOut(listOf(mediaAdapter.getPhotoAt(mediaViewPager.currentItem).photo.id), strip = true, lowResolution = false, removeAfterwards = false, shareType = GalleryFragment.GalleryViewModel.SHARE_USE_AS) }
        }
        view.findViewById<ImageButton>(R.id.share_button).setOnClickListener {
            mediaAdapter.getPhotoAt(mediaViewPager.currentItem).photo.let { photo ->
                if (photo.mimeType.startsWith("video")) playerViewModel.pause(Uri.EMPTY)

                val photoIds = listOf(photo.id)
                if (parentFragmentManager.findFragmentByTag(SHARE_OUT_DIALOG) == null)
                    ShareOutDialogFragment.newInstance(mimeTypes = galleryModel.getMimeTypes(photoIds), showRemoveAfterwards = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaStore.canManageMedia(requireContext()) else false)
                        ?.show(parentFragmentManager, SHARE_OUT_DIALOG) ?: run { galleryModel.shareOut(photoIds, strip = false, lowResolution = false, removeAfterwards = false) }
            }
        }
        view.findViewById<ImageButton>(R.id.lespas_button).setOnClickListener {
            // Copy or Move still can not be decided yet, so we won't call galleryModel.registerNextInLine here, wait until destinationModel result emitted
            //galleryModel.registerNextInLine(getNextInLine(removeLocalCopyOnly = false))
            galleryModel.add(listOf(mediaAdapter.getPhotoAt(mediaViewPager.currentItem).photo.id))
        }

/*
        destinationModel.getDestination().observe(viewLifecycleOwner) {
            it?.let {
                if (destinationModel.shouldRemoveOriginal()) { mediaAdapter.getGalleryMediaAt(mediaViewPager.currentItem).let { galleryMedia ->
                    // Remove local copy only, leave archive copy alone
                    // If file is IS_REMOTE, then an ACTION_MOVER_ON_SERVER will be carried out later, result in remote copy being removed
                    galleryModel.registerNextInLine(getNextInLine(removeLocal = galleryMedia.isLocal() || galleryMedia.atLocal(), removeRemote = galleryMedia.isRemote()))
                }}
            }
        }
*/

        parentFragmentManager.setFragmentResultListener(DestinationDialogFragment.KEY_REMOVE_ORIGINAL, viewLifecycleOwner) { _, result ->
            if (result.getBoolean(DestinationDialogFragment.KEY_REMOVE_ORIGINAL)) { mediaAdapter.getGalleryMediaAt(mediaViewPager.currentItem).let { galleryMedia ->
                // Remove local copy only, leave archive copy alone
                // If file is IS_REMOTE, then an ACTION_MOVER_ON_SERVER will be carried out later, result in remote copy being removed
                galleryModel.registerNextInLine(getNextInLine(removeLocal = galleryMedia.isLocal() || galleryMedia.atLocal(), removeRemote = galleryMedia.isRemote()))
            }}
        }

        parentFragmentManager.setFragmentResultListener(GalleryDeletionDialogFragment.GALLERY_DELETION_DIALOG_RESULT_KEY, viewLifecycleOwner) { _, bundle ->
            if (bundle.getBoolean(GalleryDeletionDialogFragment.GALLERY_DELETION_DIALOG_RESULT_KEY)) {
                val removeLocal = bundle.getBoolean(GalleryDeletionDialogFragment.DELETE_LOCAL_RESULT_KEY)
                val removeRemote = bundle.getBoolean(GalleryDeletionDialogFragment.DELETE_REMOTE_RESULT_KEY)
                galleryModel.registerNextInLine(getNextInLine(removeLocal , removeRemote))
                galleryModel.remove(listOf(mediaAdapter.getPhotoAt(mediaViewPager.currentItem).photo.id), removeLocal = removeLocal, removeArchive = removeRemote)
            }
        }


        // Share out dialog result handler
        parentFragmentManager.setFragmentResultListener(ShareOutDialogFragment.SHARE_OUT_DIALOG_RESULT_KEY, viewLifecycleOwner) { _, bundle ->
            if (bundle.getBoolean(ShareOutDialogFragment.SHARE_OUT_DIALOG_RESULT_KEY, true))
                galleryModel.shareOut(
                    photoIds = listOf(mediaAdapter.getPhotoAt(mediaViewPager.currentItem).photo.id),
                    strip = bundle.getBoolean(ShareOutDialogFragment.STRIP_RESULT_KEY, false),
                    lowResolution = bundle.getBoolean(ShareOutDialogFragment.LOW_RESOLUTION_RESULT_KEY, false),
                    removeAfterwards = bundle.getBoolean(ShareOutDialogFragment.REMOVE_AFTERWARDS_RESULT_KEY, false),
                )
        }

        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                when {
                    folderArgument == GalleryFragment.TRASH_FOLDER -> galleryModel.trash.collect { setList(it) }                                        // Trash view
                    folderArgument == GalleryFragment.ALL_FOLDER -> galleryModel.medias.collect { galleryMedias ->                                      // All folder view
                        setList(
                            when(galleryModel.currentFilter.value) {
                                GalleryFragment.FILTER_BY_LOCAL_ONLY -> galleryMedias?.filter { it.isLocal() }
                                GalleryFragment.FILTER_BY_ARCHIVED -> galleryMedias?.filter { it.atRemote() }
                                else -> galleryMedias
                            }
                        )
                    }
                    folderArgument.indexOf('/') == -1 -> galleryModel.mediasInFolder(folderArgument).collect { galleryMedias ->      // Single main folder view
                        setList(
                            when(galleryModel.currentFilter.value) {
                                GalleryFragment.FILTER_BY_LOCAL_ONLY -> galleryMedias?.filter { it.isLocal() }
                                GalleryFragment.FILTER_BY_ARCHIVED -> galleryMedias?.filter { it.atRemote() }
                                else -> galleryMedias
                            }
                        )
                    }
                    else -> galleryModel.medias.collect { setList(it?.filter { item -> item.fullPath == folderArgument }) }                             // Launched as viewer in a folder
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        mediaAdapter.setPauseVideo(true)
    }

    override fun onStop() {
        super.onStop()
        try {
            if (mediaAdapter.currentList.isNotEmpty() && mediaAdapter.getPhotoAt(mediaViewPager.currentItem).photo.mimeType.startsWith("video")) handler.postDelayed({ playerViewModel.pause(Uri.EMPTY) }, 300)
        } catch (_: IndexOutOfBoundsException) {}
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putInt(KEY_DISPLAY_OPTION, previousTitleBarDisplayOption)
        mediaAdapter.setPauseVideo(false)
    }

    override fun onDestroyView() {
        imageLoaderModel.saveSessionVolumePercentage(playerViewModel.getVolume())

        handler.removeCallbacksAndMessages(null)
        mediaViewPager.adapter = null

        // Quick immersive
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            window.decorView.setOnSystemUiVisibilityChangeListener(null)
        }
        Tools.setImmersive(window, false)
        (requireActivity() as AppCompatActivity).apply {
            requestedOrientation = previousOrientationSetting
            supportActionBar?.show()
        }

        if (isAndroid15) window.desiredHdrHeadroom = 0f

        super.onDestroyView()
    }

    override fun onDestroy() {
        // BACK TO NORMAL UI
        handlerBottomControl.removeCallbacksAndMessages(null)

        super.onDestroy()
    }

    private fun getNextInLine(removeLocal: Boolean, removeRemote: Boolean): String {
        val currentMedia = mediaAdapter.getGalleryMediaAt(mediaViewPager.currentItem)
        return when {
            // Media existed on both side, user request to remove the archive copy only
            currentMedia.isBoth() && !removeLocal && removeRemote -> currentMedia.media.photo.id
            // Media existed on both side, user request to remove the local copy only, hence photo's remote fileId should be returned
            currentMedia.isBoth() && removeLocal && !removeRemote -> currentMedia.remoteFileId
            // Item to be deleted is not the last one in the list, next in line will be the next one
            mediaViewPager.currentItem < mediaAdapter.currentList.size - 1 -> mediaAdapter.getPhotoAt(mediaViewPager.currentItem + 1).photo.id
            // Item to be deleted is the last one in the list and the only one in list, next in line is ""
            mediaViewPager.currentItem == 0 -> ""
            // Item to be deleted is the last one in the list and there are more than one left after deletion, next in line will be the previous one
            else -> mediaAdapter.getPhotoAt(mediaViewPager.currentItem - 1).photo.id
        }
    }

    private fun setList(localMedias: List<GalleryFragment.GalleryMedia>?) {
        if (!localMedias.isNullOrEmpty()) {
            val scrollToId = galleryModel.getCurrentPhotoId().substringAfterLast('/')

            requireArguments().getString(ARGUMENT_SUBFOLDER, "").let { subFolder ->
                when {
                    subFolder.isEmpty() -> localMedias
                    subFolder == GalleryFolderViewFragment.CHIP_FOR_ALL_TAG -> localMedias
                    folderArgument == GalleryFragment.ALL_FOLDER -> localMedias.filter { it.appName == subFolder }
                    else -> localMedias.filter { it.fullPath == subFolder }
                }
            }.let { filtered ->
                if (filtered.isEmpty()) parentFragmentManager.popBackStack()
                else {
                    val scrollToPosition = filtered.indexOfFirst { it.media.photo.id.substringAfterLast('/') == scrollToId }
                    // Pixel camera launch Gallery with the latest shot's uri, which might not be in MediaStore yet, so we wait for the next round of collection
                    if (scrollToPosition == -1) return
                    else mediaAdapter.submitList(filtered) {
                        mediaViewPager.setCurrentItem(scrollToPosition, false)
                        mediaAdapter.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.ALLOW
                    }
                }
            }
        }
    }

    // Toggle visibility of bottom controls and system decoView
    private val handlerBottomControl = Handler(Looper.getMainLooper())
    private fun toggleBottomControls(state: Boolean?) {
        handlerBottomControl.removeCallbacksAndMessages(null)
        handlerBottomControl.post(if (state ?: !controlsContainer.isVisible) showBottomControls else hideBottomControls)
    }

    private val hideBottomControls = Runnable {
        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())

        TransitionManager.beginDelayedTransition(controlsContainer, Slide(Gravity.BOTTOM).apply { duration = 200 })
        controlsContainer.isVisible = false
        handlerBottomControl.removeCallbacksAndMessages(null)
    }
    private val showBottomControls = Runnable {
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())

        TransitionManager.beginDelayedTransition(controlsContainer, Slide(Gravity.BOTTOM).apply { duration = 200 })
        controlsContainer.isVisible = true
        mediaAdapter.getGalleryMediaAt(mediaViewPager.currentItem).run {
            localIndicator.isActivated = atLocal()
            archiveIndicator.isActivated = atRemote()
        }
        handlerBottomControl.postDelayed(hideBottomControls, AUTO_HIDE_DELAY_MILLIS)
    }

    class MediaSlideAdapter(
        context: Context, private val basePath: String, displayWidth: Int, playerViewModel: VideoPlayerViewModel,
        clickListener: (Boolean?) -> Unit, imageLoader: (GalleryFragment.GalleryMedia, ImageView?, String) -> Unit, panoLoader: (GalleryFragment.GalleryMedia, ImageView?, PLManager, PLSphericalPanorama) -> Unit, cancelLoader: (View) -> Unit
    ): SeamlessMediaSliderAdapter<GalleryFragment.GalleryMedia>(context, displayWidth, SliderMediaDiffCallback(), playerViewModel, clickListener, imageLoader, panoLoader, cancelLoader) {
        override fun getItemTransitionName(position: Int): String = getItem(position).media.photo.id
        override fun getItemMimeType(position: Int): String = getItem(position).media.photo.mimeType
        override fun getVideoItem(position: Int): VideoItem = with(getItem(position).media) {
            if (Tools.isPhotoFromGallery(photo)) VideoItem(photo.id.toUri(), photo.mimeType, photo.width, photo.height, photo.id.substringAfterLast('/'))
            else VideoItem("${basePath}/${remotePath}/${photo.name}".toUri(), photo.mimeType, photo.width, photo.height, photo.id)
        }
        override fun isMotionPhoto(position: Int): Boolean = Tools.isMotionPhoto(getItem(position).media.photo.shareId)

        fun getGalleryMediaAt(position: Int): GalleryFragment.GalleryMedia = currentList[position]
        fun getPhotoAt(position: Int): NCShareViewModel.RemotePhoto = currentList[position].media
    }

    class SliderMediaDiffCallback : DiffUtil.ItemCallback<GalleryFragment.GalleryMedia>() {
        override fun areItemsTheSame(oldItem: GalleryFragment.GalleryMedia, newItem: GalleryFragment.GalleryMedia): Boolean = oldItem.media.photo.id == newItem.media.photo.id
        override fun areContentsTheSame(oldItem: GalleryFragment.GalleryMedia, newItem: GalleryFragment.GalleryMedia): Boolean = true
    }

    companion object {
        private const val AUTO_HIDE_DELAY_MILLIS = 3000L // The number of milliseconds to wait after user interaction before hiding the system UI.

        private const val INFO_DIALOG = "INFO_DIALOG"
        private const val SHARE_OUT_DIALOG = "SHARE_OUT_DIALOG"
        private const val GALLERY_SLIDE_REQUEST_KEY = "GALLERY_SLIDE_REQUEST_KEY"

        private const val KEY_DISPLAY_OPTION = "KEY_DISPLAY_OPTION"

        private const val ARGUMENT_FOLDER = "ARGUMENT_FOLDER"
        private const val ARGUMENT_SUBFOLDER = "ARGUMENT_SUBFOLDER"

        @JvmStatic
        fun newInstance(folder: String, subFolder: String = "") = GallerySlideFragment().apply {
            arguments = Bundle().apply {
                putString(ARGUMENT_FOLDER, folder)
                putString(ARGUMENT_SUBFOLDER, subFolder)
            }
        }
    }
}