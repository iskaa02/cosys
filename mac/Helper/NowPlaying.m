// Loaded by /usr/bin/perl, which macOS still lets use the private MediaRemote framework (since macOS 15.4 other
// processes get empty now-playing info; sending commands still works from the app itself). Cosys runs:
//   /usr/bin/perl -e '<DynaLoader glue>' and calls cosys_np_stream, which prints one JSON line per change.
#import <Foundation/Foundation.h>
#import <ImageIO/ImageIO.h>
#include <dlfcn.h>

typedef void (*MRGetInfo)(dispatch_queue_t, void (^)(NSDictionary *));
typedef void (*MRGetPlaying)(dispatch_queue_t, void (^)(BOOL));
typedef void (*MRRegister)(dispatch_queue_t);

static MRGetInfo getInfo;
static MRGetPlaying getPlaying;
static NSString *lastLine;
static NSString *lastArtKey;

static NSString *jpegBase64(NSData *data) {
    if (data.length == 0) return @"";
    CGImageSourceRef src = CGImageSourceCreateWithData((__bridge CFDataRef)data, NULL);
    if (!src) return @"";
    NSDictionary *opts = @{ (id)kCGImageSourceCreateThumbnailFromImageAlways: @YES, (id)kCGImageSourceThumbnailMaxPixelSize: @160,
                            (id)kCGImageSourceCreateThumbnailWithTransform: @YES };
    CGImageRef img = CGImageSourceCreateThumbnailAtIndex(src, 0, (__bridge CFDictionaryRef)opts);
    CFRelease(src);
    if (!img) return @"";
    NSMutableData *out = [NSMutableData data];
    CGImageDestinationRef dst = CGImageDestinationCreateWithData((__bridge CFMutableDataRef)out, CFSTR("public.jpeg"), 1, NULL);
    CGImageDestinationAddImage(dst, img, (__bridge CFDictionaryRef)@{ (id)kCGImageDestinationLossyCompressionQuality: @0.8 });
    CGImageDestinationFinalize(dst);
    CFRelease(dst);
    CGImageRelease(img);
    return [out base64EncodedStringWithOptions:0];
}

static void emit(void) {
    getInfo(dispatch_get_main_queue(), ^(NSDictionary *info) {
        getPlaying(dispatch_get_main_queue(), ^(BOOL playing) {
            NSMutableDictionary *m = [NSMutableDictionary dictionary];
            NSString *title = info[@"kMRMediaRemoteNowPlayingInfoTitle"];
            if (title.length == 0) {
                m[@"active"] = @NO;
            } else {
                NSString *artist = info[@"kMRMediaRemoteNowPlayingInfoArtist"] ?: @"";
                NSString *album = info[@"kMRMediaRemoteNowPlayingInfoAlbum"] ?: @"";
                double dur = [info[@"kMRMediaRemoteNowPlayingInfoDuration"] doubleValue];
                double elapsed = [info[@"kMRMediaRemoteNowPlayingInfoElapsedTime"] doubleValue];
                NSDate *ts = info[@"kMRMediaRemoteNowPlayingInfoTimestamp"] ?: [NSDate date];
                double rate = [info[@"kMRMediaRemoteNowPlayingInfoPlaybackRate"] doubleValue];
                m[@"active"] = @YES;
                m[@"title"] = title; m[@"artist"] = artist; m[@"album"] = album;
                m[@"playing"] = @(playing);
                m[@"dur"] = @((long long)(dur * 1000));
                m[@"pos"] = @((long long)(elapsed * 1000));
                m[@"at"] = @((long long)(ts.timeIntervalSince1970 * 1000));
                m[@"speed"] = @(rate > 0 ? rate : 1.0);
                NSString *artKey = [NSString stringWithFormat:@"%@|%@|%@", title, artist, album];
                NSData *art = info[@"kMRMediaRemoteNowPlayingInfoArtworkData"];
                // Artwork often arrives in a later update than the title, so resend it once it shows up.
                NSString *artKeyWithData = [artKey stringByAppendingFormat:@"|%lu", (unsigned long)art.length];
                if (![artKeyWithData isEqualToString:lastArtKey]) { lastArtKey = artKeyWithData; m[@"art"] = jpegBase64(art); }
            }
            NSData *json = [NSJSONSerialization dataWithJSONObject:m options:NSJSONWritingSortedKeys error:nil];
            NSString *line = [[NSString alloc] initWithData:json encoding:NSUTF8StringEncoding];
            NSMutableDictionary *cmp = [m mutableCopy]; [cmp removeObjectForKey:@"art"];
            NSString *sig = [[NSString alloc] initWithData:[NSJSONSerialization dataWithJSONObject:cmp options:NSJSONWritingSortedKeys error:nil] encoding:NSUTF8StringEncoding];
            if (m[@"art"] == nil && [sig isEqualToString:lastLine]) return;
            lastLine = sig;
            printf("%s\n", line.UTF8String);
            fflush(stdout);
        });
    });
}

void cosys_np_stream(void) {
    void *h = dlopen("/System/Library/PrivateFrameworks/MediaRemote.framework/MediaRemote", RTLD_NOW);
    getInfo = (MRGetInfo)dlsym(h, "MRMediaRemoteGetNowPlayingInfo");
    getPlaying = (MRGetPlaying)dlsym(h, "MRMediaRemoteGetNowPlayingApplicationIsPlaying");
    MRRegister reg = (MRRegister)dlsym(h, "MRMediaRemoteRegisterForNowPlayingNotifications");
    if (!getInfo || !getPlaying) { printf("{\"error\":\"MediaRemote unavailable\"}\n"); fflush(stdout); return; }
    if (reg) reg(dispatch_get_main_queue());
    for (NSString *name in @[ @"kMRMediaRemoteNowPlayingInfoDidChangeNotification",
                              @"kMRMediaRemoteNowPlayingApplicationIsPlayingDidChangeNotification",
                              @"kMRMediaRemoteNowPlayingApplicationDidChangeNotification" ]) {
        [[NSNotificationCenter defaultCenter] addObserverForName:name object:nil queue:nil usingBlock:^(NSNotification *n) { emit(); }];
    }
    // Quit when Cosys goes away (stdin closes).
    dispatch_source_t in = dispatch_source_create(DISPATCH_SOURCE_TYPE_READ, STDIN_FILENO, 0, dispatch_get_main_queue());
    dispatch_source_set_event_handler(in, ^{ char b[64]; if (read(STDIN_FILENO, b, sizeof b) <= 0) exit(0); });
    dispatch_resume(in);
    // A slow poll as a safety net (some players don't post every change).
    dispatch_source_t t = dispatch_source_create(DISPATCH_SOURCE_TYPE_TIMER, 0, 0, dispatch_get_main_queue());
    dispatch_source_set_timer(t, DISPATCH_TIME_NOW, 5 * NSEC_PER_SEC, NSEC_PER_SEC);
    dispatch_source_set_event_handler(t, ^{ emit(); });
    dispatch_resume(t);
    CFRunLoopRun();
}
