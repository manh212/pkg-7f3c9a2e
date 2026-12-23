package com.sandfly.offlinelicenser;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class SyncCoordinator {
  static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
  static final ExecutorService READS = Executors.newFixedThreadPool(3);
  static final ExecutorService NETWORK = Executors.newFixedThreadPool(4);
  private SyncCoordinator() {}
}
