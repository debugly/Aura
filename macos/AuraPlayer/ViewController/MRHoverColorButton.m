#import "MRHoverColorButton.h"

@interface MRHoverColorButton () {
    NSTrackingArea *_trackingArea;
    BOOL _hovered;
    BOOL _pressed;
}
@end

@implementation MRHoverColorButton

- (instancetype)initWithFrame:(NSRect)frameRect
{
    self = [super initWithFrame:frameRect];
    if (self) {
        [self commonInit];
    }
    return self;
}

- (instancetype)initWithCoder:(NSCoder *)coder
{
    self = [super initWithCoder:coder];
    if (self) {
        [self commonInit];
    }
    return self;
}

- (void)commonInit
{
    self.translatesAutoresizingMaskIntoConstraints = NO;
    self.bordered = NO;
    self.bezelStyle = NSBezelStyleRegularSquare;
    if ([self.cell isKindOfClass:[NSButtonCell class]]) {
        ((NSButtonCell *)self.cell).highlightsBy = NSNoCellMask;
    }
    self.contentTintColor = [NSColor whiteColor];
}

- (NSColor *)highlightRedColor
{
    return [NSColor colorWithRed:229.0/255.0 green:9.0/255.0 blue:20.0/255.0 alpha:1.0];
}

- (NSColor *)pressedRedColor
{
    return [NSColor colorWithRed:180.0/255.0 green:7.0/255.0 blue:16.0/255.0 alpha:1.0];
}

- (void)refreshHoverStateFromWindow
{
    if (self.window) {
        NSPoint mouseLocation = [self.window mouseLocationOutsideOfEventStream];
        NSPoint localPoint = [self convertPoint:mouseLocation fromView:nil];
        _hovered = NSPointInRect(localPoint, self.bounds);
    } else {
        _hovered = NO;
    }
}

- (void)updateTintColor
{
    if (_pressed) {
        self.contentTintColor = [self pressedRedColor];
    } else if (self.activeHighlighted || _hovered) {
        self.contentTintColor = [self highlightRedColor];
    } else {
        self.contentTintColor = [NSColor whiteColor];
    }
}

- (void)setActiveHighlighted:(BOOL)activeHighlighted
{
    if (_activeHighlighted == activeHighlighted) {
        return;
    }
    _activeHighlighted = activeHighlighted;
    if (!activeHighlighted) {
        [self refreshHoverStateFromWindow];
    }
    [self updateTintColor];
}

- (void)updateTrackingAreas
{
    [super updateTrackingAreas];
    
    if (_trackingArea) {
        [self removeTrackingArea:_trackingArea];
    }
    
    NSTrackingAreaOptions options = NSTrackingMouseEnteredAndExited | NSTrackingActiveAlways;
    _trackingArea = [[NSTrackingArea alloc] initWithRect:self.bounds
                                                 options:options
                                                   owner:self
                                                userInfo:nil];
    [self addTrackingArea:_trackingArea];
    
    [self refreshHoverStateFromWindow];
    [self updateTintColor];
}

- (void)resetCursorRects
{
    [super resetCursorRects];
    [self addCursorRect:self.bounds cursor:[NSCursor pointingHandCursor]];
}

- (void)mouseEntered:(NSEvent *)event
{
    [super mouseEntered:event];
    _hovered = YES;
    [self updateTintColor];
}

- (void)mouseExited:(NSEvent *)event
{
    [super mouseExited:event];
    _hovered = NO;
    [self updateTintColor];
}

- (void)mouseDown:(NSEvent *)event
{
    _pressed = YES;
    [self updateTintColor];
    [super mouseDown:event];
    _pressed = NO;
    [self refreshHoverStateFromWindow];
    [self updateTintColor];
}

@end
