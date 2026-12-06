#import "MRLibraryButton.h"

@interface MRLibraryButtonCell : NSButtonCell
@end

@implementation MRLibraryButtonCell
- (void)drawImage:(NSImage *)image withFrame:(NSRect)frame inView:(NSView *)controlView
{
    if (self.imagePosition == NSImageLeading && self.title.length) {
        frame.origin.x -= 4;
    }
    [super drawImage:image withFrame:frame inView:controlView];
}
@end

@interface MRLibraryButton ()
@property (nonatomic, strong) NSTrackingArea *hoverArea;
@property (nonatomic) BOOL hovered;
@end

@implementation MRLibraryButton
+ (Class)cellClass { return MRLibraryButtonCell.class; }

+ (instancetype)buttonWithTitle:(NSString *)title symbol:(NSString *)symbol target:(id)target action:(SEL)action
{
    MRLibraryButton *button = [self buttonWithTitle:title target:target action:action];
    button.translatesAutoresizingMaskIntoConstraints = NO;
    button.bordered = NO;
    button.wantsLayer = YES;
    button.layer.cornerRadius = 7;
    button.font = [NSFont systemFontOfSize:12 weight:NSFontWeightSemibold];
    [button setSymbol:symbol];
    button.alignment = NSTextAlignmentCenter;
    button.imagePosition = title.length ? NSImageLeading : NSImageOnly;
    button.imageHugsTitle = YES;
    [button refreshColors];
    return button;
}

- (void)setSymbol:(NSString *)symbol
{
    if (!symbol.length) {
        self.image = nil;
        return;
    }
    self.image = [[NSImage imageWithSystemSymbolName:symbol accessibilityDescription:nil]
                  imageWithSymbolConfiguration:[NSImageSymbolConfiguration configurationWithPointSize:12 weight:NSFontWeightMedium]];
}

- (void)setEmphasized:(BOOL)emphasized
{
    _emphasized = emphasized;
    [self refreshColors];
}

- (void)setAccentColor:(NSColor *)accentColor
{
    _accentColor = accentColor;
    [self refreshColors];
}

- (void)setEnabled:(BOOL)enabled
{
    [super setEnabled:enabled];
    self.alphaValue = enabled ? 1 : 0.42;
}

- (void)refreshColors
{
    NSColor *ink = self.accentColor ?: (self.emphasized ? [NSColor colorWithRed:0.56 green:0.80 blue:1 alpha:1] : [NSColor colorWithWhite:0.9 alpha:1]);
    self.contentTintColor = ink;
    BOOL tinted = (self.accentColor != nil || self.emphasized);
    self.layer.backgroundColor = [ink colorWithAlphaComponent:(self.hovered ? 0.22 : (tinted ? 0.14 : 0.07))].CGColor;
    self.layer.borderWidth = 0.75;
    self.layer.borderColor = [ink colorWithAlphaComponent:(tinted ? 0.42 : 0.15)].CGColor;
}

- (void)updateTrackingAreas
{
    [super updateTrackingAreas];
    if (self.hoverArea) [self removeTrackingArea:self.hoverArea];
    self.hoverArea = [[NSTrackingArea alloc] initWithRect:NSZeroRect options:NSTrackingActiveInKeyWindow | NSTrackingMouseEnteredAndExited | NSTrackingInVisibleRect owner:self userInfo:nil];
    [self addTrackingArea:self.hoverArea];
}

- (void)mouseEntered:(NSEvent *)event { self.hovered = YES; [self refreshColors]; }
- (void)mouseExited:(NSEvent *)event { self.hovered = NO; [self refreshColors]; }
@end
