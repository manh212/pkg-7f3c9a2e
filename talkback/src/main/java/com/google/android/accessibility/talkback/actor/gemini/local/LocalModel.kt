/*
 * Copyright 2026 Backtalk contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.actor.gemini.local

/**
 * An on-device model that Meridian can run on the phone via LiteRT-LM. The files come from the
 * LiteRT community on Hugging Face, and Meridian checks each download against the SHA-256 recorded
 * here.
 *
 * Curated for strong Vietnamese understanding across low, medium, and high RAM devices:
 * - Text-only Qwen3 / Qwen3.5 models for fast offline Task Assistant execution (`supportsVision = false`).
 * - Multimodal Gemma 4 and Qwen3.5-VL models for screen/image description (`supportsVision = true`).
 */
data class LocalModel(
  val id: String,
  val name: String,
  val repo: String,
  /** The name of the file in [repo]. */
  val fileName: String,
  /** The name to keep the file under on the phone, when it is not just [id]. */
  private val localName: String? = null,
  val sizeBytes: Long,
  val sha256: String,
  /** About how much total RAM a phone needs to run the model comfortably. */
  val minTotalRamGib: Int,
  val note: String,
  /** The longest prompt plus answer, or null to use what the model file says. */
  val maxTokens: Int? = null,
  val license: String = "Apache-2.0",
  val experimental: Boolean = false,
  /**
   * Whether the model keeps to the JSON format that Describe screen / Task Assistant asks for.
   * Others are asked for plain sentences.
   */
  val writesJson: Boolean = false,
  /** Whether the model accepts images (false for text-only task-assistant models). */
  val supportsVision: Boolean = true,
) {
  val localFileName: String
    get() = localName ?: "$id.litertlm"

  val minTotalRamBytes: Long
    get() = minTotalRamGib * GIB

  val url: String
    get() = "https://huggingface.co/$repo/resolve/main/$fileName"

  companion object {
    private const val GIB = 1024L * 1024L * 1024L

    val entries: List<LocalModel> = listOf(
    LocalModel(
      id = "qwen35-0.8b-int8",
      name = "Qwen3.5 0.8B INT8 (siêu nhẹ, giao việc)",
      repo = "litert-community/Qwen3.5-0.8B",
      fileName = "Qwen3.5-0.8B_int8.litertlm",
      sizeBytes = 964_657_152L,
      sha256 = "d6702088983b3a997db5299558a37d2fd924a94daf2b09bd42c4e618c6f694a4",
      minTotalRamGib = 3,
      note = "Siêu nhẹ cho máy RAM 3–4 GB, hiểu tiếng Việt tốt cho giao việc ngoại tuyến (~920 MB).",
      maxTokens = 4096,
      writesJson = true,
      supportsVision = false,
    ),
    LocalModel(
      id = "qwen3-1.7b-int4",
      name = "Qwen3 1.7B INT4 (nhẹ, giao việc)",
      repo = "litert-community/Qwen3-1.7B",
      fileName = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
      sizeBytes = 977_184_032L,
      sha256 = "2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8",
      minTotalRamGib = 4,
      note = "Nhanh và gọn cho máy RAM 4–6 GB, giao việc tiếng Việt ổn định (~932 MB).",
      maxTokens = 4096,
      writesJson = true,
      supportsVision = false,
    ),
    LocalModel(
      id = "qwen35-2b-int8",
      name = "Qwen3.5 2B INT8 (giao việc, khuyên dùng)",
      repo = "litert-community/Qwen3.5-2B",
      fileName = "Qwen3.5-2B_int8.litertlm",
      sizeBytes = 2_119_843_840L,
      sha256 = "c2438cb9c050220e667366b4beeca4daac56e693b226420674f53fc40f007c49",
      minTotalRamGib = 6,
      note = "Khuyên dùng cho máy RAM 6–8 GB. Hiểu tiếng Việt tự nhiên và sinh lệnh rất ổn định (~1,97 GB).",
      maxTokens = 4096,
      writesJson = true,
      supportsVision = false,
    ),
    LocalModel(
      id = "qwen35-4b-int4",
      name = "Qwen3.5 4B INT4 (giao việc cao cấp)",
      repo = "litert-community/Qwen3.5-4B",
      fileName = "Qwen3.5-4B_mixed_int4.litertlm",
      sizeBytes = 2_754_166_784L,
      sha256 = "878e5d1926ecc4930e24c62de43a7038edeeb0c57446231086b139892984a5fd",
      minTotalRamGib = 8,
      note = "Chính xác nhất cho câu lệnh tiếng Việt phức tạp nhiều bước trên máy RAM 8 GB+ (~2,57 GB).",
      maxTokens = 4096,
      writesJson = true,
      supportsVision = false,
    ),
    LocalModel(
      id = "e2b",
      name = "Gemma 4 E2B (hình ảnh & giao việc, khuyên dùng)",
      repo = "litert-community/gemma-4-E2B-it-litert-lm",
      fileName = "gemma-4-E2B-it.litertlm",
      localName = "gemma-4-E2B-it.litertlm",
      sizeBytes = 2_588_147_712L,
      sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
      minTotalRamGib = 6,
      note = "Khuyên dùng cho cả mô tả màn hình lẫn giao việc tiếng Việt (~2,41 GB).",
      maxTokens = 6144,
      writesJson = true,
    ),
    LocalModel(
      id = "e4b",
      name = "Gemma 4 E4B (hình ảnh & giao việc cao cấp)",
      repo = "litert-community/gemma-4-E4B-it-litert-lm",
      fileName = "gemma-4-E4B-it.litertlm",
      localName = "gemma-4-E4B-it.litertlm",
      sizeBytes = 3_659_530_240L,
      sha256 = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
      minTotalRamGib = 8,
      note = "Trả lời tiếng Việt chi tiết hơn, phù hợp máy RAM 8 GB trở lên (~3,41 GB).",
      maxTokens = 6144,
      writesJson = true,
    ),
    LocalModel(
      id = "gemma4-12b",
      name = "Gemma 4 12B (hình ảnh & giao việc siêu lớn)",
      repo = "litert-community/gemma-4-12B-it-litert-lm",
      fileName = "gemma-4-12B-it.litertlm",
      sizeBytes = 6_883_278_368L,
      sha256 = "58fd31b778ca2c21c80d634fb34fc5a89d11d563a38dfd3cbf1b40dbf252a8b6",
      minTotalRamGib = 16,
      note = "Rất lớn, chất lượng cao nhất cho máy RAM 16 GB trở lên (~6,41 GB).",
      maxTokens = 6144,
      experimental = true,
      writesJson = true,
    ),
    LocalModel(
      id = "qwen35-vl-0.8b",
      name = "Qwen3.5 0.8B Vision (hình ảnh nhẹ)",
      repo = "litert-community/Qwen3.5-0.8B",
      fileName = "Qwen3.5-0.8B-VL_int8.litertlm",
      sizeBytes = 1_303_724_032L,
      sha256 = "7413f51eafb82e7cf0b707fa506eddfc76c10433b26fa8f0dc2f051970d2feb5",
      minTotalRamGib = 4,
      note = "Mô tả ảnh và đọc chữ tiếng Việt nhẹ cho máy RAM 4 GB (~1,21 GB).",
      maxTokens = 4096,
      experimental = true,
    ),
    LocalModel(
      id = "qwen35-vl-2b",
      name = "Qwen3.5 2B Vision (hình ảnh tiếng Việt)",
      repo = "litert-community/Qwen3.5-2B",
      fileName = "Qwen3.5-2B-VL_int8.litertlm",
      sizeBytes = 3_152_429_056L,
      sha256 = "90ece8de37537b757ef21075a7d17c14bc11ac29793dada058a5be7c3fe03ccc",
      minTotalRamGib = 6,
      note = "Mô tả ảnh và nhận diện chữ tiếng Việt tốt cho máy RAM 6–8 GB (~2,94 GB).",
      maxTokens = 4096,
      experimental = true,
    ),
    )

    val E2B: LocalModel = entries.first { it.id == "e2b" }
    val E4B: LocalModel = entries.first { it.id == "e4b" }

    fun fromId(id: String?): LocalModel? = entries.firstOrNull { it.id == id }
  }
}
