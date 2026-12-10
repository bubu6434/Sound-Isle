package com.soundtrack.app;

import java.util.List;

/** 音乐源接口：搜索只取元数据，播放/下载时再解析 */
public interface Source {
    String id();

    String label();

    String tag();

    List<Track> search(String keyword, int size) throws Exception;

    void resolve(Track t) throws Exception;
}