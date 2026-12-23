package com.sandfly.offlinelicenser;

import android.content.Context;
import io.meridian.licensing.VpsStore;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

final class EnrollmentService {
  private EnrollmentService() {}
  static VpsStore create(Context context) throws Exception {
    return new VpsStore(context, "");
  }
}
