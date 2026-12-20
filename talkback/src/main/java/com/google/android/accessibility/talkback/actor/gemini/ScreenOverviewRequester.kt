/*
 * Copyright 2026 Meridian contributors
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

package com.google.android.accessibility.talkback.actor.gemini

import android.util.Base64
import android.util.Log
import com.google.android.accessibility.gemineye.api.AccessibilityTree
import com.google.android.accessibility.gemineye.screenoverview.json.MessageType
import com.google.android.accessibility.gemineye.screenoverview.json.ParseException
import com.google.android.accessibility.gemineye.screenoverview.json.Parser
import com.google.android.accessibility.gemineye.screenoverview.json.ScreenOverview
import com.google.android.accessibility.gemineye.screenoverview.json.ScreenQueryAnswer
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.actor.gemini.DataFieldUtils.GeminiResponse
import com.google.android.accessibility.talkback.actor.gemini.GeminiActor.ErrorReason
import com.google.android.accessibility.talkback.actor.gemini.GeminiActor.FinishReason
import com.google.android.accessibility.talkback.actor.gemini.GeminiRestRequestPerformer.GeminiRestResponseCallback
import com.google.android.accessibility.talkback.actor.gemini.screenqa.OverviewResponse
import com.google.android.accessibility.talkback.actor.gemini.screenqa.ScreenTree
import org.json.JSONArray
import org.json.JSONObject

/** How a screen request is worded, which depends on who answers it. */
internal enum class PromptStyle {
  CLOUD,
  ON_DEVICE,
  ON_DEVICE_SHORT,
  ON_DEVICE_PLAIN,
}

/**
 * Sends screen overview and screen question requests using concise Vietnamese prompts tailored for
 * blind Meridian users.
 */
internal class ScreenOverviewRequester(
  private val style: () -> PromptStyle = { PromptStyle.CLOUD },
  private val performRequest: (JSONObject, GeminiRestResponseCallback) -> Unit,
  private val describeFailure: (GeminiFailure) -> String? = { null },
  private val appName: (CharSequence) -> String? = { null },
) {
  private val parser = Parser()

  fun requestOverview(command: GeminiCommand.ScreenOverview, safetySettings: JSONArray) {
    val style = style()
    val tree = ScreenTree.fromNode(command.focusedNode)
    val instructions =
      when (style) {
        PromptStyle.CLOUD -> OVERVIEW_INSTRUCTIONS
        PromptStyle.ON_DEVICE -> ON_DEVICE_OVERVIEW_INSTRUCTIONS
        PromptStyle.ON_DEVICE_SHORT -> SHORT_OVERVIEW_INSTRUCTIONS
        PromptStyle.ON_DEVICE_PLAIN -> null
      }
    val prompt =
      if (instructions == null) {
        val app = command.focusedNode.packageName?.let(appName)
        val appLine = if (app.isNullOrBlank()) "" else "Ứng dụng đang mở là $app.\n\n"
        val textLine =
          if (tree.texts.isEmpty()) ""
          else "\n$PLAIN_OVERVIEW_TEXTS ${tree.texts.joinToString("; ")}"
        "$PLAIN_OVERVIEW_START\n\n$appLine$PLAIN_OVERVIEW_INSTRUCTIONS\n${languageInstruction()}" +
          textLine
      } else {
        "$instructions\n${languageInstruction()}\n\nDanh sách thành phần:\n${nodes(tree, style)}"
      }
    send(
      prompt,
      style,
      command.screenshot,
      safetySettings,
      command.listener,
      parse = { json ->
        OverviewResponse.Success(parser.parseScreenOverview(json), tree, command.screenshot)
      },
      fallback = { text ->
        OverviewResponse.Success(
          ScreenOverview(summary = ScreenJsonRepair.fallbackText(text, "summary")),
          tree,
          command.screenshot,
        )
      },
      plain = { text ->
        OverviewResponse.Success(ScreenOverview(summary = text), tree, command.screenshot)
      },
    )
  }

  fun requestQuery(command: GeminiCommand.ScreenQuery, safetySettings: JSONArray) {
    val style = style()
    val history =
      command.chatHistory.orEmpty().joinToString(separator = "\n") {
        val speaker = if (it.messageType == MessageType.USER) "USER" else "MODEL"
        "$speaker: ${it.message}"
      }
    val instructions =
      when (style) {
        PromptStyle.CLOUD -> QUERY_INSTRUCTIONS
        PromptStyle.ON_DEVICE -> ON_DEVICE_QUERY_INSTRUCTIONS
        PromptStyle.ON_DEVICE_SHORT -> SHORT_QUERY_INSTRUCTIONS
        PromptStyle.ON_DEVICE_PLAIN -> PLAIN_QUERY_INSTRUCTIONS
      }
    val prompt =
      "$instructions\n${languageInstruction()}\n\nDanh sách thành phần:\n${nodeList(command.a11yTree, style)}" +
        "\n\nHội thoại trước đó:\n$history\n\nCâu hỏi: ${command.query}"
    send(
      prompt,
      style,
      command.screenshot,
      safetySettings,
      command.listener,
      parse = { json ->
        OverviewResponse.QueryAnswer(
          parser.parseScreenQueryAnswer(json),
          command.a11yTree,
          command.screenshot,
        )
      },
      fallback = { text ->
        OverviewResponse.QueryAnswer(
          ScreenQueryAnswer(answer = ScreenJsonRepair.fallbackText(text, "answer")),
          command.a11yTree,
          command.screenshot,
        )
      },
      plain = { text ->
        OverviewResponse.QueryAnswer(
          ScreenQueryAnswer(answer = text),
          command.a11yTree,
          command.screenshot,
        )
      },
    )
  }

  private fun send(
    prompt: String,
    style: PromptStyle,
    screenshot: ByteArray,
    safetySettings: JSONArray,
    listener: GeminiResponseCallback<OverviewResponse>,
    parse: (String) -> OverviewResponse,
    fallback: (String) -> OverviewResponse,
    plain: (String) -> OverviewResponse,
  ) {
    if (screenshot.isEmpty()) {
      listener.onError(ErrorReason.NO_IMAGE)
      return
    }
    Log.d(TAG, "Prompt is ${prompt.length} characters, style=$style")
    val postData =
      DataFieldUtils.createPostDataJson(
        prompt,
        Base64.encodeToString(screenshot, Base64.NO_WRAP),
        safetySettings,
      )
    if (style != PromptStyle.ON_DEVICE_PLAIN) {
      postData.getJSONObject("generationConfig").put("responseMimeType", "application/json")
    }
    performRequest(
      postData,
      object : GeminiRestResponseCallback {
        override fun onResponse(response: GeminiResponse) {
          val text = response.text()
          if (response.finishReason() != DataFieldUtils.FINISH_REASON_STOP || text == null) {
            Log.e(
              TAG,
              "Gemini gave no answer, finish reason ${response.finishReason()}, " +
                "block reason ${response.blockReason()}",
            )
            listener.onResponse(FinishReason.ERROR_BLOCKED, error(FinishReason.ERROR_BLOCKED))
            return
          }
          if (BuildConfig.DEBUG) {
            Log.d(TAG, "Model answer (${text.length} characters): ${text.take(1500)}")
          }
          if (style == PromptStyle.ON_DEVICE_PLAIN) {
            if (text.isBlank()) {
              listener.onResponse(
                FinishReason.ERROR_PARSING_RESULT,
                error(FinishReason.ERROR_PARSING_RESULT),
              )
            } else {
              listener.onResponse(FinishReason.STOP, plain(text.trim()))
            }
            return
          }
          val parsed =
            try {
              if (text.isBlank()) null else parse(ScreenJsonRepair.repair(text))
            } catch (e: ParseException) {
              Log.w(TAG, "Could not parse the screen answer (${text.length} characters)", e)
              null
            } catch (e: RuntimeException) {
              Log.w(TAG, "Could not parse the screen answer (${text.length} characters)", e)
              null
            }
          if (parsed != null) {
            listener.onResponse(FinishReason.STOP, parsed)
          } else {
            if (style == PromptStyle.CLOUD || text.isBlank()) {
              listener.onResponse(
                FinishReason.ERROR_PARSING_RESULT,
                error(FinishReason.ERROR_PARSING_RESULT),
              )
            } else {
              listener.onResponse(FinishReason.STOP, fallback(text))
            }
          }
        }

        override fun onFailure(failure: GeminiFailure) {
          listener.onResponse(
            FinishReason.ERROR_RESPONSE,
            OverviewResponse.Error(
              errorReason = null,
              finishReason = FinishReason.ERROR_RESPONSE,
              message = describeFailure(failure),
            ),
          )
        }

        override fun onCancelled() {
          listener.onError(ErrorReason.JOB_CANCELLED)
        }
      },
    )
  }

  private fun error(finishReason: FinishReason) =
    OverviewResponse.Error(errorReason = null, finishReason = finishReason)

  private fun nodes(tree: ScreenTree, style: PromptStyle): String =
    if (style == PromptStyle.ON_DEVICE_SHORT || style == PromptStyle.ON_DEVICE_PLAIN) {
      tree.compactDescription
    } else {
      tree.description
    }

  private fun nodeList(tree: AccessibilityTree, style: PromptStyle): String =
    (tree as? ScreenTree)?.let { nodes(it, style) }.orEmpty()

  private fun languageInstruction(): String =
    "Trả lời hoàn toàn bằng tiếng Việt tự nhiên, không dùng markdown hay ký hiệu trang trí."

  companion object {
    private const val TAG = "ScreenOverviewRequester"
    private const val UI_ELEMENT_FORMAT =
      """Mỗi phần tử giao diện là một đối tượng gồm các trường:
- "label": tên điều khiển hiển thị trên màn hình.
- "description": công dụng của điều khiển trong một câu ngắn.
- "type": một trong các giá trị button, floating_action_button, text_field, header, checkbox, menu, slider, tab, link.
- "parent_container": một trong các giá trị tab_bar, top_navigation, bottom_navigation, side_menu, filters, post, list_item, main_content.
- "potentiallyMatchingNodes": danh sách các đối tượng dạng {"uniqueId": 12} tương ứng với mã số thành phần khớp nhất."""

    private const val OVERVIEW_INSTRUCTIONS =
      """Bạn là trợ lý mô tả toàn màn hình cho người khiếm thị dùng trình đọc màn hình Meridian. Bạn nhận được ảnh chụp màn hình và danh sách thành phần giao diện có đánh số.
Chỉ mô tả đúng những gì đang hiển thị trên màn hình, không suy đoán và không bảo người dùng hãy chạm vào nút hay tự thao tác.

Chỉ trả về một đối tượng JSON với các trường sau:
- "summary": 2 đến 4 câu ngắn gọn nêu rõ màn hình đang mở ứng dụng hoặc trang gì, nội dung chính là gì, kể cả hình ảnh, biểu đồ hoặc chữ trong ảnh. Không liệt kê máy móc từng nút.
- "top_images": tối đa 3 mô tả ngắn về các hình ảnh quan trọng trên màn hình, hoặc danh sách rỗng nếu không có.
- "top_ui_elements": tối đa 6 điều khiển chính trên màn hình.

$UI_ELEMENT_FORMAT"""

    private const val QUERY_INSTRUCTIONS =
      """Bạn là trợ lý mô tả màn hình cho người khiếm thị dùng trình đọc màn hình Meridian. Bạn nhận được ảnh chụp màn hình, danh sách thành phần giao diện, hội thoại trước đó và câu hỏi.
Chỉ trả lời dựa trên những gì thực sự thấy trên màn hình, không suy đoán và không bảo người dùng tự chạm vào màn hình.

Chỉ trả về một đối tượng JSON với các trường sau:
- "answer": câu trả lời rõ ràng, ngắn gọn bằng văn bản thuần.
- "ui_elements": các điều khiển liên quan đến câu trả lời, hoặc danh sách rỗng.

$UI_ELEMENT_FORMAT"""

    private const val ON_DEVICE_OVERVIEW_INSTRUCTIONS =
      """Bạn là trợ lý mô tả toàn màn hình cho người khiếm thị dùng trình đọc màn hình Meridian. Bạn nhận được ảnh chụp màn hình và danh sách thành phần giao diện.
Chỉ mô tả đúng những gì thấy trên màn hình, không suy đoán, không bảo người dùng chạm vào nút.

Chỉ trả về một đối tượng JSON với các trường:
- "summary": 2 đến 4 câu ngắn gọn nêu rõ màn hình đang hiển thị gì, gồm cả hình ảnh và chữ trong ảnh. Không liệt kê từng nút.
- "top_images": tối đa 3 mô tả ngắn về hình ảnh quan trọng trên màn hình, hoặc danh sách rỗng.

Ví dụ: {"summary": "Đang ở cuộc trò chuyện với Nam. Tin nhắn mới nhất hỏi về bữa tối.", "top_images": ["Ảnh một chú chó trên bãi biển"]}"""

    private const val ON_DEVICE_QUERY_INSTRUCTIONS =
      """Bạn là trợ lý mô tả màn hình cho người khiếm thị dùng trình đọc màn hình Meridian. Bạn nhận được ảnh chụp màn hình, danh sách thành phần, hội thoại trước đó và câu hỏi.
Chỉ trả lời đúng những gì hiển thị, không suy đoán, không bảo người dùng tự thao tác.

Chỉ trả về một đối tượng JSON với một trường "answer": câu trả lời ngắn gọn bằng văn bản thuần.

Ví dụ: {"answer": "Tin nhắn mới nhất gửi lúc 20 giờ 15 phút."}"""

    private const val SHORT_OVERVIEW_INSTRUCTIONS =
      """Bạn là trợ lý mô tả màn hình cho người khiếm thị dùng Meridian. Bạn nhận được ảnh chụp màn hình và danh sách thành phần.
Chỉ mô tả đúng những gì thấy, không suy đoán, không bảo người dùng chạm vào nút.

Chỉ trả về một đối tượng JSON với các trường:
- "summary": 2 đến 3 câu ngắn nêu rõ màn hình đang mở gì và nội dung chính, gồm cả ảnh hoặc chữ trong ảnh.
- "top_images": tối đa 2 mô tả ngắn về ảnh thật trên màn hình, hoặc danh sách rỗng.

Ví dụ: {"summary": "Đang ở cuộc trò chuyện với Nam. Tin nhắn mới nhất hỏi về bữa tối.", "top_images": []}"""

    private const val SHORT_QUERY_INSTRUCTIONS =
      """Bạn là trợ lý mô tả màn hình cho người khiếm thị dùng Meridian. Bạn nhận được ảnh chụp màn hình, danh sách thành phần, hội thoại trước đó và câu hỏi.
Chỉ trả lời đúng những gì thấy, không suy đoán, không bảo người dùng tự thao tác.

Chỉ trả về một đối tượng JSON với một trường "answer": câu trả lời ngắn bằng văn bản thuần.

Ví dụ: {"answer": "Nút Gửi nằm ở góc dưới bên phải."}"""

    private const val PLAIN_OVERVIEW_START = "Bạn mô tả màn hình điện thoại cho người khiếm thị dùng Meridian."
    private const val PLAIN_OVERVIEW_INSTRUCTIONS =
      "Trong 2 câu ngắn, hãy nói màn hình này đang hiển thị gì. Chỉ nói những gì nhìn thấy, không suy đoán, không bảo người dùng chạm vào nút. Trả lời bằng câu văn thường."
    private const val PLAIN_OVERVIEW_TEXTS =
      "Khi nhắc tên mục nào, chép đúng nguyên văn từ danh sách này:"

    private const val PLAIN_QUERY_INSTRUCTIONS =
      """Bạn là trợ lý mô tả màn hình cho người khiếm thị dùng Meridian. Bạn nhận được ảnh chụp màn hình, danh sách chữ và điều khiển trên màn hình, hội thoại trước đó và câu hỏi.
Chỉ trả lời đúng những gì thấy, không bảo người dùng tự thao tác. Trả lời bằng câu văn thường, không dùng JSON."""
  }
}
