#import <Cocoa/Cocoa.h>

NS_ASSUME_NONNULL_BEGIN

@interface MRHoverColorButton : NSButton

/// When YES, keeps the button in its red highlight state until reset to NO.
@property (nonatomic, assign) BOOL activeHighlighted;

@end

NS_ASSUME_NONNULL_END
