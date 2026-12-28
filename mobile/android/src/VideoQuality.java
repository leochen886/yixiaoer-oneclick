package cn.yaojin.camera;

/** One setting for future recordings and gallery imports. Never applied to an existing outbox file. */
enum VideoQuality {
    HD("高清",1080,8000000),
    FAST("快速",720,2500000),
    LITE("极速",480,1200000);

    static final int AUDIO_BITRATE=128000;
    final String label;
    final int side,bitrate;

    VideoQuality(String label,int side,int bitrate) {
        this.label=label;
        this.side=side;
        this.bitrate=bitrate;
    }
    static VideoQuality read(String value) {
        for(VideoQuality q:values()) if(q.name().equals(value)) return q;
        return FAST;
    }
    int recordBitrate(int width) {
        return this==HD && width<1920 ? 4800000 : bitrate;
    }
    // A common camera offers 1280x720 and 640x480, but no wide 480p profile.
    // Keep 16:9 (and the chosen bitrate) rather than stretching a 4:3 camera image.
    double cameraScore(int width,int height) {
        if(height<=0 || width<height || width>1920 || height>1080) return Double.POSITIVE_INFINITY;
        double aspectError=Math.abs(16d/9-width/(double)height);
        if(this==HD) return aspectError*10000+1920-width;
        return aspectError*10000+Math.abs(height-side)+(height<side?450:0);
    }
    boolean worthEncoding(long bytes,long durationUs) {
        // Skip a lossy pass when reducing to the target would save less than 10 percent.
        return this!=HD && durationUs>0 && bytes*.9>(bitrate+AUDIO_BITRATE)*durationUs/8000000d;
    }
}
