package com.offlinescanner.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.offlinescanner.app.OfflineScannerApp
import com.offlinescanner.app.ui.camera.CameraScreen
import com.offlinescanner.app.ui.camera.CameraViewModel
import com.offlinescanner.app.ui.crop.CropScreen
import com.offlinescanner.app.ui.crop.CropViewModel
import com.offlinescanner.app.ui.list.HomeScreen
import com.offlinescanner.app.ui.list.HomeViewModel
import com.offlinescanner.app.ui.logs.DiagnosticsScreen
import com.offlinescanner.app.ui.logs.DiagnosticsViewModel
import com.offlinescanner.app.ui.ocr.OcrTextScreen
import com.offlinescanner.app.ui.ocr.OcrTextViewModel
import com.offlinescanner.app.ui.preview.DocumentScreen
import com.offlinescanner.app.ui.preview.DocumentViewModel
import com.offlinescanner.app.ui.preview.PagePreviewScreen

object AppRoutes {
    const val HOME = "home"
    const val CAMERA = "camera/{targetDocId}"
    const val CAMERA_NEW = "camera/new"

    fun camera(docId: String?): String = "camera/${docId ?: "new"}"

    const val DOCUMENT = "document/{docId}"

    fun document(docId: String): String = "document/$docId"

    const val PAGE = "page/{docId}/{pageId}"

    fun page(docId: String, pageId: String): String = "page/$docId/$pageId"

    const val OCR_TEXT = "ocr/{docId}"

    fun ocrText(docId: String): String = "ocr/$docId"

    const val CROP = "crop/{docId}/{pageId}?fromNew={fromNew}"

    fun crop(docId: String, pageId: String, fromNew: Boolean): String =
        "crop/$docId/$pageId?fromNew=$fromNew"

    const val DIAGNOSTICS = "diagnostics"
}

@Composable
fun AppNavHost() {
    val navController = rememberNavController()
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as OfflineScannerApp }

    NavHost(
        navController = navController,
        startDestination = AppRoutes.HOME,
    ) {
        composable(AppRoutes.HOME) {
            val viewModel: HomeViewModel = viewModel(
                factory = HomeViewModel.factory(app),
            )
            HomeScreen(
                onOpenDocument = { docId -> navController.navigate(AppRoutes.document(docId)) },
                onOpenCamera = { navController.navigate(AppRoutes.CAMERA_NEW) },
                onOpenDiagnostics = { navController.navigate(AppRoutes.DIAGNOSTICS) },
                onOpenCrop = { docId, pageId ->
                    navController.navigate(AppRoutes.crop(docId, pageId, fromNew = true))
                },
                viewModel = viewModel,
            )
        }

        composable(
            route = AppRoutes.CAMERA,
            arguments = listOf(navArgument("targetDocId") { type = NavType.StringType }),
        ) { entry ->
            val rawTarget = entry.arguments?.getString("targetDocId") ?: "new"
            val targetDocId = rawTarget.takeUnless { it == "new" }
            val viewModel: CameraViewModel = viewModel(
                factory = CameraViewModel.factory(app, targetDocId),
            )
            CameraScreen(
                onClose = { navController.popBackStack() },
                onPageReady = { docId, pageId ->
                    navController.navigate(AppRoutes.crop(docId, pageId, fromNew = targetDocId == null)) {
                        // 拍摄完成后移除相机页，直接进入裁剪与滤镜页；返回时到文档详情。
                        popUpTo(AppRoutes.CAMERA) { inclusive = true }
                    }
                },
                viewModel = viewModel,
            )
        }

        composable(
            route = AppRoutes.DOCUMENT,
            arguments = listOf(navArgument("docId") { type = NavType.StringType }),
        ) { entry ->
            val docId = entry.arguments?.getString("docId").orEmpty()
            val viewModel: DocumentViewModel = viewModel(
                factory = DocumentViewModel.factory(app, docId),
            )
            DocumentScreen(
                onBack = { navController.popBackStack() },
                onOpenPage = { pageId -> navController.navigate(AppRoutes.page(docId, pageId)) },
                onEditPage = { pageId ->
                    navController.navigate(AppRoutes.crop(docId, pageId, fromNew = false))
                },
                onAddFromCamera = { navController.navigate(AppRoutes.camera(docId)) },
                onOpenOcrText = { navController.navigate(AppRoutes.ocrText(docId)) },
                viewModel = viewModel,
            )
        }

        composable(
            route = AppRoutes.CROP,
            arguments = listOf(
                navArgument("docId") { type = NavType.StringType },
                navArgument("pageId") { type = NavType.StringType },
                navArgument("fromNew") {
                    type = NavType.BoolType
                    defaultValue = false
                },
            ),
        ) { entry ->
            val docId = entry.arguments?.getString("docId").orEmpty()
            val pageId = entry.arguments?.getString("pageId").orEmpty()
            val fromNew = entry.arguments?.getBoolean("fromNew") ?: false
            val viewModel: CropViewModel = viewModel(
                factory = CropViewModel.factory(app, docId, pageId),
            )
            val finish: () -> Unit = {
                if (fromNew) {
                    // 新文档首次裁剪：裁剪页直接替换为文档详情，返回键不再回到相机或裁剪页。
                    navController.navigate(AppRoutes.document(docId)) {
                        popUpTo(AppRoutes.CROP) { inclusive = true }
                    }
                } else {
                    navController.popBackStack()
                }
            }
            CropScreen(
                onDone = finish,
                onCancel = finish,
                viewModel = viewModel,
            )
        }

        composable(
            route = AppRoutes.PAGE,
            arguments = listOf(
                navArgument("docId") { type = NavType.StringType },
                navArgument("pageId") { type = NavType.StringType },
            ),
        ) { entry ->
            val docId = entry.arguments?.getString("docId").orEmpty()
            val pageId = entry.arguments?.getString("pageId").orEmpty()
            val viewModel: DocumentViewModel = viewModel(
                factory = DocumentViewModel.factory(app, docId),
            )
            PagePreviewScreen(
                pageId = pageId,
                onBack = { navController.popBackStack() },
                viewModel = viewModel,
            )
        }

        composable(
            route = AppRoutes.OCR_TEXT,
            arguments = listOf(navArgument("docId") { type = NavType.StringType }),
        ) { entry ->
            val docId = entry.arguments?.getString("docId").orEmpty()
            val viewModel: OcrTextViewModel = viewModel(
                factory = OcrTextViewModel.factory(app, docId),
            )
            OcrTextScreen(
                onBack = { navController.popBackStack() },
                viewModel = viewModel,
            )
        }

        composable(AppRoutes.DIAGNOSTICS) {
            val viewModel: DiagnosticsViewModel = viewModel(
                factory = DiagnosticsViewModel.factory(app),
            )
            DiagnosticsScreen(
                onBack = { navController.popBackStack() },
                viewModel = viewModel,
            )
        }
    }
}
