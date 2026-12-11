//
//  MRRemoteCastServer.h
//  AuraPlayer
//
//  LAN HTTP remote-control receiver & pairing QR generator for macOS.
//

#import <Cocoa/Cocoa.h>

NS_ASSUME_NONNULL_BEGIN

/// Posted on main thread when a paired phone pushes video, audio, or photos.
/// userInfo keys: @"type" (@"video"|@"audio"|@"image"), @"urls" (NSArray<NSString *>),
/// @"titles" (NSArray<NSString *>), @"rotations" (NSArray<NSNumber *>),
/// @"startIndex" (NSNumber), @"phoneName" (NSString).
extern NSString *const MRRemoteCastPlaybackNotification;

/// Posted on main thread when a phone successfully pairs with this Mac.
/// userInfo keys: @"phoneName" (NSString).
extern NSString *const MRRemoteCastPairedNotification;

@interface MRRemoteCastServer : NSObject

+ (instancetype)sharedServer;

@property (nonatomic, readonly) BOOL running;
@property (nonatomic, readonly) uint16_t boundPort;

- (void)startIfNeeded;
- (void)stop;

- (NSString *)deviceId;
- (NSString *)deviceName;
- (NSString *)pairToken;
- (NSString *)resetPairToken;
- (NSArray<NSString *> *)pairedPhoneNames;

- (NSString *)localIPv4Address;
- (NSString *)pairURLString;
- (nullable NSImage *)pairQRCodeImageWithSize:(CGFloat)pixelSize;

/// Presents or updates the built-in dark photo viewer window for cast images.
+ (void)presentRemoteImages:(NSArray<NSString *> *)urls
                     titles:(NSArray<NSString *> *)titles
                  rotations:(NSArray<NSNumber *> *)rotations
                 startIndex:(NSInteger)startIndex
                  phoneName:(NSString *)phoneName;
+ (void)closeRemoteImageViewer;

@end

NS_ASSUME_NONNULL_END
