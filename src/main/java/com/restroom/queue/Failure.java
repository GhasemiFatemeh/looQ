package com.restroom.queue;

public class Failure extends RuntimeException {
  final int status;

  public Failure(String code, int status) {
    super(code);
    this.status = status;
  }
}
