package com.qb20nh.cbbg.dev;

import io.netty.buffer.ByteBuf;
import io.netty.util.ByteProcessor;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;

/**
 * Supplies the Netty 4.1 methods missing from the 1.7.10 development SDK's PacketBuffer. Keep every
 * operation on the original buffer, including its indices and reference count. ByteBuf declares
 * equals and hashCode abstract. Both game subclasses delegate them to this same buffer.
 */
// skipcq: JAVA-W0100
public abstract class LegacyPacketBuffer extends ByteBuf {
  private final ByteBuf wrapped;

  protected LegacyPacketBuffer(ByteBuf wrapped) {
    this.wrapped = wrapped;
  }

  @Override
  public boolean isReadOnly() {
    return wrapped.isReadOnly();
  }

  @Override
  public ByteBuf asReadOnly() {
    return wrapped.asReadOnly();
  }

  @Override
  public short getShortLE(int index) {
    return wrapped.getShortLE(index);
  }

  @Override
  public int getUnsignedShortLE(int index) {
    return wrapped.getUnsignedShortLE(index);
  }

  @Override
  public int getMediumLE(int index) {
    return wrapped.getMediumLE(index);
  }

  @Override
  public int getUnsignedMediumLE(int index) {
    return wrapped.getUnsignedMediumLE(index);
  }

  @Override
  public int getIntLE(int index) {
    return wrapped.getIntLE(index);
  }

  @Override
  public long getUnsignedIntLE(int index) {
    return wrapped.getUnsignedIntLE(index);
  }

  @Override
  public long getLongLE(int index) {
    return wrapped.getLongLE(index);
  }

  @Override
  public int getBytes(int index, FileChannel channel, long position, int length)
      throws IOException {
    return wrapped.getBytes(index, channel, position, length);
  }

  @Override
  public CharSequence getCharSequence(int index, int length, Charset charset) {
    return wrapped.getCharSequence(index, length, charset);
  }

  @Override
  public ByteBuf setShortLE(int index, int value) {
    return wrapped.setShortLE(index, value);
  }

  @Override
  public ByteBuf setMediumLE(int index, int value) {
    return wrapped.setMediumLE(index, value);
  }

  @Override
  public ByteBuf setIntLE(int index, int value) {
    return wrapped.setIntLE(index, value);
  }

  @Override
  public ByteBuf setLongLE(int index, long value) {
    return wrapped.setLongLE(index, value);
  }

  @Override
  public int setBytes(int index, FileChannel channel, long position, int length)
      throws IOException {
    return wrapped.setBytes(index, channel, position, length);
  }

  @Override
  public int setCharSequence(int index, CharSequence value, Charset charset) {
    return wrapped.setCharSequence(index, value, charset);
  }

  @Override
  public short readShortLE() {
    return wrapped.readShortLE();
  }

  @Override
  public int readUnsignedShortLE() {
    return wrapped.readUnsignedShortLE();
  }

  @Override
  public int readMediumLE() {
    return wrapped.readMediumLE();
  }

  @Override
  public int readUnsignedMediumLE() {
    return wrapped.readUnsignedMediumLE();
  }

  @Override
  public int readIntLE() {
    return wrapped.readIntLE();
  }

  @Override
  public long readUnsignedIntLE() {
    return wrapped.readUnsignedIntLE();
  }

  @Override
  public long readLongLE() {
    return wrapped.readLongLE();
  }

  @Override
  public ByteBuf readRetainedSlice(int length) {
    return wrapped.readRetainedSlice(length);
  }

  @Override
  public CharSequence readCharSequence(int length, Charset charset) {
    return wrapped.readCharSequence(length, charset);
  }

  @Override
  public int readBytes(FileChannel channel, long position, int length) throws IOException {
    return wrapped.readBytes(channel, position, length);
  }

  @Override
  public ByteBuf writeShortLE(int value) {
    return wrapped.writeShortLE(value);
  }

  @Override
  public ByteBuf writeMediumLE(int value) {
    return wrapped.writeMediumLE(value);
  }

  @Override
  public ByteBuf writeIntLE(int value) {
    return wrapped.writeIntLE(value);
  }

  @Override
  public ByteBuf writeLongLE(long value) {
    return wrapped.writeLongLE(value);
  }

  @Override
  public int writeBytes(FileChannel channel, long position, int length) throws IOException {
    return wrapped.writeBytes(channel, position, length);
  }

  @Override
  public int writeCharSequence(CharSequence value, Charset charset) {
    return wrapped.writeCharSequence(value, charset);
  }

  @Override
  public int forEachByte(ByteProcessor processor) {
    return wrapped.forEachByte(processor);
  }

  @Override
  public int forEachByte(int index, int length, ByteProcessor processor) {
    return wrapped.forEachByte(index, length, processor);
  }

  @Override
  public int forEachByteDesc(ByteProcessor processor) {
    return wrapped.forEachByteDesc(processor);
  }

  @Override
  public int forEachByteDesc(int index, int length, ByteProcessor processor) {
    return wrapped.forEachByteDesc(index, length, processor);
  }

  @Override
  public ByteBuf retainedSlice() {
    return wrapped.retainedSlice();
  }

  @Override
  public ByteBuf retainedSlice(int index, int length) {
    return wrapped.retainedSlice(index, length);
  }

  @Override
  public ByteBuf retainedDuplicate() {
    return wrapped.retainedDuplicate();
  }

  @Override
  public ByteBuf touch() {
    return wrapped.touch();
  }

  @Override
  public ByteBuf touch(Object hint) {
    return wrapped.touch(hint);
  }
}
