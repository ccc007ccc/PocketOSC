# The final shared library already uses ThinLTO. Keep shader compilation precise.
add_compile_options(-Oz -g0 -flto=thin -ffunction-sections -fdata-sections)
